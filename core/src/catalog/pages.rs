mod transfer;
use super::*;
use std::{
    hash::{DefaultHasher, Hash, Hasher},
    path::Path,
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
    visible: (usize, usize),
    targets: Vec<usize>,
}

impl ReaderFocus {
    fn start(&mut self, id: u64, book: u64, index: usize) -> bool {
        if id <= self.id {
            return false;
        }
        self.id = id;
        self.page = Some((book, index));
        self.visible = (index, index);
        self.targets.clear();
        true
    }

    fn wants(&self, book: u64, target: usize) -> bool {
        self.page.is_some_and(|(active, _)| active == book)
            && ((self.visible.0..=self.visible.1).contains(&target)
                || self.targets.contains(&target))
    }

    fn stop(&mut self, id: u64) {
        if id >= self.id {
            self.id = id;
            self.page = None;
        }
    }
}

static POSITION: LazyLock<Mutex<ReaderFocus>> = LazyLock::new(Default::default);

pub(super) fn visible_file(path: &Path) -> bool {
    let position = POSITION.lock().unwrap();
    let Some((book, _)) = position.page else {
        return false;
    };
    path.parent()
        .and_then(Path::file_name)
        .and_then(|n| n.to_str())
        .and_then(|n| u64::from_str_radix(n, 16).ok())
        == Some(book)
        && path
            .file_name()
            .and_then(|n| n.to_str())
            .and_then(|n| n.parse::<usize>().ok())
            .is_some_and(|index| (position.visible.0..=position.visible.1).contains(&index))
}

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
async fn resolve(
    http: &reqwest::Client,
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
        let response = http
            .post(api)
            .header("Cookie", cookie)
            .header("Referer", page)
            .json(&data)
            .send()
            .await
            .map_err(network::classify)
            .and_then(checked_page);
        match response {
            Ok(r) => {
                if let Ok(resp) = r.json::<V>().await {
                    let fragment = format!("{}{}", string(&resp, "i3"), string(&resp, "i6"));
                    *reload = reload_key(&fragment);
                    match page_html(&fragment, original) {
                        Ok((url, _)) => return Ok(url),
                        Err("limit") => return Err("limit"),
                        _ => (),
                    }
                }
            }
            Err(code @ ("limit" | "rate_limited")) => return Err(code),
            _ => (),
        }
    }
    let mut request = http.get(page).header("Cookie", cookie);
    if fresh {
        if let Some(k) = reload.as_ref() {
            request = request.query(&[("nl", k)])
        }
    }
    let bytes = metadata_body(request.send().await.map_err(network::classify)?).await?;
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

fn checked_page(response: reqwest::Response) -> R<reqwest::Response> {
    if response.status().as_u16() == 429 { return Err("rate_limited"); }
    check_status(response.status().as_u16())?;
    Ok(response)
}

async fn metadata_body(response: reqwest::Response) -> R<Vec<u8>> {
    let mut response = checked_page(response)?;
    if response
        .headers()
        .get("content-type")
        .is_some_and(|h| h.as_bytes().starts_with(b"image"))
    {
        return Err("denied");
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "transfer")? {
        if bytes.len() + chunk.len() > 8_388_608 {
            return Err("parse");
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(bytes)
}

async fn download(
    http: &reqwest::Client,
    base: &str,
    cookie: &str,
    page: &str,
    img: &str,
) -> R<reqwest::Response> {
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
        let mut req = http.get(u.clone()).header("Referer", page);
        if u.as_str().starts_with(base) {
            req = req.header("Cookie", cookie)
        }
        let r = req.send().await.map_err(network::classify)?;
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
        let r = checked_page(r)?;
        if !r
            .headers()
            .get("content-type")
            .is_some_and(|h| h.as_bytes().starts_with(b"image/"))
        {
            return Err("expired");
        }
        return Ok(r);
    }
    Err("expired")
}

// The gallery HTML carries a batch of /s/ links. Share each fetch across pages.
type Groups = std::collections::VecDeque<((u64, usize), Arc<tokio::sync::OnceCell<V>>)>;
static GROUPS: LazyLock<Mutex<Groups>> = LazyLock::new(Default::default);

async fn preview_group(
    book: u64,
    number: usize,
    refresh: bool,
    fetch: impl AsyncFnOnce() -> R<V>,
) -> R<V> {
    let key = (book, number);
    let flight = {
        let mut groups = GROUPS.lock().unwrap();
        let existing = groups
            .iter()
            .position(|(k, _)| *k == key)
            .and_then(|i| groups.remove(i))
            .map(|(_, f)| f);
        let f = existing
            .filter(|f| !refresh || f.get().is_none())
            .unwrap_or_default();
        groups.push_back((key, f.clone()));
        if groups.len() > 24 {
            groups.pop_front();
        }
        f
    };
    flight.get_or_try_init(|| fetch()).await.cloned()
}

async fn locate(http: &reqwest::Client, v: &V, g: &V, index: usize, base: &str, book: u64) -> R<V> {
    let matches = |p: &&V| p["index"].as_u64() == Some(index as u64);
    let initial = v["batch"].as_array();
    if let Some(found) = initial.and_then(|a| a.iter().find(matches)) {
        return Ok(found.clone());
    }
    // A partial or non-first batch does not establish the site's group size.
    let size = initial
        .filter(|items| {
            !items.is_empty()
                && items
                    .iter()
                    .enumerate()
                    .all(|(i, p)| p["index"].as_u64() == Some(i as u64))
        })
        .map_or(0, Vec::len);
    let mut page = index.checked_div(size).unwrap_or(0);
    for _ in 0..2 {
        let batch = preview_group(book, page, v["retry"] == "yes", async || {
            let endpoint = same(&format!("{}?p={page}", string(g, "url")), base)?;
            let r = http
                .get(endpoint)
                .header("Cookie", string(v, "session"))
                .send()
                .await
                .map_err(network::classify)?;
            let bytes = metadata_body(r).await?;
            let mut response = parse(&String::from_utf8_lossy(&bytes), base, Some(g.clone()))?;
            let batch = response["previews"].take();
            if batch.as_array().is_none_or(Vec::is_empty) {
                return Err("preview_missing");
            }
            Ok(batch)
        })
        .await?;
        let items = batch.as_array().ok_or("parse")?;
        if let Some(found) = items.iter().find(matches) {
            same(string(found, "url"), base)?;
            return if v["op"] == "preview_batch" {
                Ok(json!({"items":items}))
            } else {
                Ok(found.clone())
            };
        }
        if page != 0 {
            break;
        }
        page = index / items.len();
        if page == 0 {
            break;
        }
    }
    Err("preview_missing")
}

struct PageRequest<'a> {
    input: &'a V,
    gallery: &'a V,
    path: &'a Path,
    book: u64,
    gid: u64,
    target: usize,
    base: &'a str,
    cookie: &'a str,
}

impl PageRequest<'_> {
    async fn locate(&self, http: &reqwest::Client) -> R<Url> {
        let batch: V = serde_json::from_str(string(self.input, "previews")).map_err(|_| "parse")?;
        let query = json!({"session":self.cookie,"batch":batch,"retry":self.input["retry"]});
        let found = locate(
            http,
            &query,
            self.gallery,
            self.target,
            self.base,
            self.book,
        )
        .await?;
        let page = same(string(&found, "url"), self.base)?;
        if !page.path().starts_with("/s/")
            || !page
                .path()
                .ends_with(&format!("/{}-{}", self.gid, self.target + 1))
        {
            return Err("invalid_link");
        }
        Ok(page)
    }
}

// The visible interval is already served by the reader. All N speculative
// slots follow the direction of travel and stop at the gallery boundary.
fn preload_order(first:usize,last:usize,total:usize,backward:bool,count:usize)->Vec<usize> {
    if backward {
        (0..first).rev().take(count).collect()
    } else {
        (last.saturating_add(1)..total).take(count).collect()
    }
}

fn window_plan(v:&V, first:usize,last:usize,total:usize,count:usize)->(Vec<usize>,usize) {
    let targets=preload_order(first,last,total,v["backward"]=="true",count);
    let decode = if v["rapid"]=="true" { 2 } else { count };
    let near=decode.min(targets.len());
    (targets,near)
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
    let original = v["quality"] == "original";
    let mut hash = DefaultHasher::new();
    (base, cookie, gid, string(&g, "token"), original).hash(&mut hash);
    let book = hash.finish();
    if op == "preview_batch" {
        let mut query = v.clone();
        query["batch"] = json!([]);
        let (http, _) = network::page_http();
        return transfer::RUNTIME.block_on(locate(&http, &query, &g, index, base, book));
    }
    let dir = image_cache::root(v)?.join(format!("{book:x}"));
    let at = |i: usize| dir.join(i.to_string());
    if matches!(op, "page_status" | "retry_page") {
        return transfer::status(
            &at(index),
            op == "retry_page" && !original && v["offline"] != "true",
        );
    }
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
            .unwrap_or(8);
        let mut position = POSITION.lock().unwrap();
        if !position.start(focus_id, book, index) {
            return Err("cancelled");
        }
        let concurrency = string(v,"preloadConcurrency").parse().unwrap_or(0);
        transfer::set_concurrency(concurrency);
        let (targets, mut decode_count) = if original || v["foreground"] == "false" {
            (Vec::new(), 0)
        } else {
            window_plan(v, first, last, total, count)
        };
        if v["lowMemory"] == "true" { decode_count = 0; }
        position.visible = (first, last);
        position.targets.clone_from(&targets);
        return Ok(json!({"targets": targets, "decodeCount":decode_count,"networkLimit":transfer::concurrency()}));
    }
    let distance = string(v, "distance").parse::<usize>().unwrap_or(1).max(1);
    let adjacent = if v["backward"] == "true" {
        index.checked_sub(distance)
    } else {
        index.checked_add(distance).filter(|i| *i < total)
    };
    let current = || {
        let focus = POSITION.lock().unwrap();
        focus.id >= focus_id && adjacent.is_some_and(|target| focus.wants(book, target))
    };
    if op == "preload" && (!current() || original || adjacent.is_none()) {
        return Ok(json!({}));
    }
    let target = if op == "preload" {
        adjacent.unwrap_or(index)
    } else {
        index
    };
    if !original && v["downloading"] != "yes" && v["skipLocal"] != "yes" {
        if let Some(file) = super::library::offline(v, gid, target) {
            if file.to_string_lossy().starts_with("content://") {
                return Ok(json!({"path":file,"cacheHit":true,"local":true}));
            }
            if let Ok(mut result) = cached_page(&file) {
                result["local"] = json!(true);
                return Ok(result);
            }
        }
    }
    if v["offline"] == "true" {
        return Err("missing");
    }
    let mut path = at(target);
    if op == "reader" && v["stage"] == "yes" && v["retry"] == "yes" {
        let lease = string(v,"lease").parse::<u64>().map_err(|_|"storage")?;
        path = path.with_extension(format!("refresh-{lease}"));
    }
    image_cache::protect(v, &path)?;
    if path.is_file() && v["retry"] != "yes" {
        if let Ok(result) = cached_page(&path) {
            return Ok(result);
        }
    }
    if base == EX && cookie.is_empty() {
        return Err("guest");
    }
    let viewer = string(v, "viewer")
        .parse::<u64>()
        .unwrap_or(if op == "preload" { focus_id } else { 0 });
    let page = PageRequest {
        input: v,
        gallery: &g,
        path: &path,
        book,
        gid,
        target,
        base,
        cookie,
    };
    let output = transfer::load(&page, viewer, original);
    if output == Err("cancelled")
        && op == "reader"
        && (viewer == 0 || POSITION.lock().unwrap().wants(book, target))
    {
        return transfer::load(&page, viewer, original);
    }
    output
}

pub(super) fn cached_page(path: &Path) -> R<V> {
    page_result(
        path,
        image::ImageReader::open(path).map_err(|_| "storage")?,
        true,
    )
}

fn page_result(
    path: &Path,
    reader: image::ImageReader<impl std::io::BufRead + std::io::Seek>,
    hit: bool,
) -> R<V> {
    let reader = reader.with_guessed_format().map_err(|_| "storage")?;
    match reader.into_dimensions() {
        Ok((width, height)) => {
            Ok(json!({"path":path,"width":width,"height":height,"cacheHit":hit}))
        }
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
        image::RgbImage::new(17, 39)
            .save_with_format(&path, image::ImageFormat::Png)
            .unwrap();
        assert_eq!(
            cached_page(&path).unwrap(),
            json!({
                "path":path,"width":17,"height":39,"cacheHit":true
            })
        );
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
    fn focus_keeps_a_prefetch_promoted_to_visible() {
        let mut focus = ReaderFocus::default();
        focus.start(1, 11, 0);
        focus.targets = vec![1, 2];
        assert!(focus.wants(11, 1));
        focus.start(2, 11, 1);
        assert!(focus.wants(11, 1));
        assert!(!focus.wants(11, 2));
        assert!(!focus.wants(12, 1));
        focus.stop(2);
        assert!(!focus.wants(11, 1));
    }

    #[test]
    fn three_groups_reuse_target_links() {
        let (http, _) = network::page_http();
        transfer::RUNTIME.block_on(async {
            let gallery = json!({"url":"https://e-hentai.org/g/199/ab/"});
            let batch =
                |i| json!({"index":i,"url":format!("https://e-hentai.org/s/token/199-{}",i+1)});
            let input = json!({"batch":[batch(0),batch(1)]});
            for i in [1, 2] {
                preview_group(123456, i, false, async || {
                    Ok(json!([batch(i * 2), batch(i * 2 + 1)]))
                })
                .await
                .unwrap();
            }
            for i in [0, 1, 2, 3, 4, 5, 3, 2, 5] {
                assert_eq!(
                    locate(&http, &input, &gallery, i, EH, 123456)
                        .await
                        .unwrap(),
                    batch(i)
                );
            }
        });
    }

    #[test]
    fn group_reuse_and_recovery() {
        transfer::RUNTIME.block_on(async {
            assert!(
                preview_group(741, 1, false, async || Err("network"))
                    .await
                    .is_err()
            );
            let items = json!([{"index":40},{"index":41}]);
            preview_group(741, 1, false, async || Ok(items.clone()))
                .await
                .unwrap();
            assert_eq!(
                preview_group(741, 1, false, async || panic!("fetched twice"))
                    .await
                    .unwrap(),
                items
            );
            assert_eq!(
                preview_group(742, 1, false, async || Err("denied")).await,
                Err("denied")
            );
        });
    }

    #[test]
    fn all_preload_slots_follow_the_visible_edge_even_during_a_fling() {
        let mut v=json!({});
        assert_eq!(window_plan(&v,0,0,40,8).0,(1..=8).collect::<Vec<_>>());
        assert_eq!(window_plan(&v,9,9,40,8).0,(10..=17).collect::<Vec<_>>());
        assert_eq!(window_plan(&v,9,11,40,8).0,(12..=19).collect::<Vec<_>>());
        v["rapid"]=json!("true");
        assert_eq!(window_plan(&v,9,9,40,8),((10..=17).collect(),2));
        v["backward"]=json!("true");
        assert_eq!(window_plan(&v,9,9,40,8).0,(1..=8).rev().collect::<Vec<_>>());
        assert_eq!(window_plan(&v,2,3,40,8).0,[1,0]);
        assert!(window_plan(&v,0,1,40,8).0.is_empty());
        assert!(preload_order(8,9,10,false,8).is_empty());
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

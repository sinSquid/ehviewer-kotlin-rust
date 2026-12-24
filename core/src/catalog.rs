mod auth;
mod library;
mod pages;
mod tags;
use base64::{Engine, engine::general_purpose::STANDARD};
use reqwest::{
    Url,
    blocking::{Client, Response},
    redirect::Policy,
};
use scraper::{ElementRef, Html, Selector};
use serde_json::{Value as V, json};
use std::{
    collections::HashMap,
    io::Read,
    sync::{Arc, LazyLock, Mutex, OnceLock},
    time::Duration,
};

type R<T> = Result<T, &'static str>;
const EH: &str = "https://e-hentai.org/";
const EX: &str = "https://exhentai.org/";
const FORUM: &str = "https://forums.e-hentai.org/index.php?act=Login&CODE=0";
static HTTP: LazyLock<Mutex<Client>> = LazyLock::new(|| {
    Mutex::new({
        Client::builder()
        .redirect(Policy::none())
        .timeout(Duration::from_secs(18))
        .connect_timeout(Duration::from_secs(7))
        .user_agent(
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36",
        )
        .build()
        .unwrap()
    })
});
fn client() -> Client {
    HTTP.lock().unwrap().clone()
}

fn checked(res: reqwest::Result<Response>) -> R<Response> {
    let r = res.map_err(|e| if e.is_timeout() { "timeout" } else { "network" })?;
    match r.status().as_u16() {
        200 => Ok(r),
        401 => Err("login"),
        403 => Err("denied"),
        404 | 410 => Err("removed"),
        429 | 509 => Err("limit"),
        _ => Err("network"),
    }
}
fn body(r: Response) -> R<Vec<u8>> {
    let mut b = Vec::new();
    r.take(8_388_609)
        .read_to_end(&mut b)
        .map_err(|_| "network")?;
    if b.len() > 8_388_608 {
        return Err("parse");
    }
    Ok(b)
}
fn string<'a>(v: &'a V, k: &str) -> &'a str {
    v[k].as_str().unwrap_or_default()
}
fn validate_home(html: &str) -> R<V> {
    let doc = Html::parse_document(html);
    if doc.select(&sel(".homebox")).next().is_some() {
        return Ok(json!({"valid":true}));
    }
    if html.contains("You must be logged in")
        || html.contains("You are not logged in")
        || doc.select(&sel("input[name=PassWord]")).next().is_some()
    {
        return Err("login");
    }
    Err("unverified")
}
fn session(raw: &str) -> R<String> {
    let mut parts = Vec::new();
    for key in ["ipb_member_id", "ipb_pass_hash", "igneous"] {
        if let Some((_, v)) = raw
            .split(';')
            .filter_map(|p| p.trim().split_once('='))
            .find(|(k, v)| {
                *k == key
                    && !v.is_empty()
                    && *v != "0"
                    && !matches!(*v, "deleted" | "mystery" | "null")
                    && v.bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"-_".contains(&b))
            })
        {
            parts.push(format!("{key}={v}"))
        } else if key != "igneous" {
            return Err("login");
        }
    }
    Ok(parts.join("; "))
}
fn same(url: &str, base: &str) -> R<Url> {
    let u = Url::parse(base)
        .unwrap()
        .join(url)
        .map_err(|_| "invalid_link")?;
    if !u.as_str().starts_with(base) {
        return Err("invalid_link");
    }
    Ok(u)
}
fn gallery(url: &str, base: &str) -> Option<V> {
    let u = same(url, base).ok()?;
    let mut p = u.path_segments()?;
    if p.next()? != "g" {
        return None;
    }
    let gid = p.next()?.parse::<u64>().ok()?;
    let token = p.next()?;
    if gid == 0 || token.is_empty() || !token.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    Some(
        json!({"gid":gid,"token":token,"url":format!("{base}g/{gid}/{token}/"),"site":if base==EH{"eh"}else{"ex"}}),
    )
}
fn sel(q: &str) -> Selector {
    Selector::parse(q).unwrap()
}
fn txt(e: ElementRef) -> String {
    e.text().collect::<Vec<_>>().join(" ").trim().to_owned()
}
fn field(e: ElementRef, q: &str) -> Option<String> {
    e.select(&sel(q)).next().map(txt)
}
fn link(e: ElementRef, q: &str) -> Option<String> {
    e.select(&sel(q)).next()?.attr("href").map(str::to_owned)
}
// Match metadata to its own comment, including comments without a score or author.
fn comment_rows(root: ElementRef) -> Vec<V> {
    let body = sel(".c6");
    let mut comments = Vec::new();
    for e in root.select(&body) {
        let container = e
            .ancestors()
            .filter_map(ElementRef::wrap)
            .find(|parent| parent.value().classes().any(|c| c == "c1"));
        let author = container.and_then(|c| field(c, ".c3 a"));
        let posted = container.and_then(|c| field(c, ".c3")).map(|header| {
            let raw = header.split(" by:").next().unwrap_or(&header).trim();
            raw.strip_prefix("Posted on ")
                .unwrap_or(raw)
                .trim()
                .to_owned()
        });
        let score = container
            .and_then(|c| field(c, "[id^=score], .c5 span"))
            .and_then(|s| s.trim().parse::<i64>().ok());
        let mut text = String::new();
        for child in e.descendants() {
            if let Some(t) = child.value().as_text() {
                text.push_str(t);
            } else if child
                .value()
                .as_element()
                .is_some_and(|el| el.name() == "br")
            {
                text.push('\n');
            }
        }
        comments.push(json!({
            "author": author, "time": posted, "score": score, "content": text.trim()
        }));
    }
    comments
}

fn parse(html: &str, base: &str, detail: Option<V>) -> R<V> {
    let doc = Html::parse_document(html);
    let root = doc.root_element();
    if root.select(&sel("input[name=PassWord]")).next().is_some() {
        return Err("login");
    }
    if html.contains("You have exceeded your image limit") || html.contains("temporarily banned") {
        return Err("limit");
    }
    if html.contains("Gallery Not Available") || html.contains("Gallery has been removed") {
        return Err("removed");
    }
    if let Some(mut g) = detail {
        g["title"] = json!(field(root, "#gn").ok_or("parse")?);
        g["category"] = json!(field(root, "#gdc"));
        g["uploader"] = json!(field(root, "#gdn"));
        g["rating"] = json!(field(root, "#rating_label"));
        for row in root.select(&sel("#gdd tr")) {
            let key = field(row, ".gdt1").unwrap_or_default();
            let val = field(row, ".gdt2");
            if key.starts_with("Length") {
                g["page_count"] = json!(
                    val.as_deref()
                        .and_then(|s| s.split_whitespace().next()?.parse::<u32>().ok())
                );
            }
            g[key.trim_end_matches(':')] = json!(val);
        }
        g["cover"] = json!(
            root.select(&sel("#gd1 [style]"))
                .find_map(|e| style_url(e.attr("style")?))
        );
        let mut tags = vec![];
        for row in root.select(&sel("#taglist tr")) {
            let ns = field(row, ".tc").unwrap_or_default();
            for t in row.select(&sel("a")) {
                tags.push(format!("{}{}", ns.trim(), txt(t)))
            }
        }
        let mut previews = vec![];
        for e in root.select(&sel("#gdt a[href]")) {
            let Some(u) = e.attr("href").and_then(|v| same(v, base).ok()) else {
                continue;
            };
            let Some((id, page)) = u
                .path()
                .rsplit_once('/')
                .and_then(|(_, s)| s.split_once('-'))
            else {
                continue;
            };
            let Some(index) = page.parse::<u32>().ok().and_then(|n| n.checked_sub(1)) else {
                continue;
            };
            if id.parse::<u64>().ok() != g["gid"].as_u64() {
                continue;
            }
            let style = e
                .select(&sel("[style]"))
                .filter_map(|e| e.attr("style"))
                .find(|s| s.contains("url("))
                .unwrap_or("");
            let nums: Vec<_> = style
                .split("px")
                .filter_map(|s| s.rsplit([':', ' ', ')']).next()?.parse::<i32>().ok())
                .collect();
            let thumb = style_url(style).or_else(|| e.select(&sel("img")).next()?.attr("src"));
            previews.push(json!({"index":index,"page_token":u.path().split('/').nth(2),"url":u.as_str(),"thumbnail":thumb,"crop":nums}));
        }
        let links: Vec<_> = root
            .select(&sel("#gnd a, #gdd a, #gright a"))
            .filter_map(|a| {
                let mut linked = gallery(a.attr("href")?, base)?;
                linked["label"] = json!(txt(a));
                Some(linked)
            })
            .collect();
        let comments = comment_rows(root);
        // A link posted in a comment can point to another gallery's full thread.
        let current_url = Url::parse(string(&g, "url")).ok();
        let has_more_comments = current_url.is_some_and(|current| {
            root.select(&sel("a[href*='hc=1']"))
                .filter(|a| {
                    !a.ancestors()
                        .filter_map(ElementRef::wrap)
                        .any(|parent| parent.value().classes().any(|c| c == "c6"))
                })
                .filter_map(|a| current.join(a.attr("href")?).ok())
                .any(|url| {
                    url.origin() == current.origin()
                        && url.path().trim_end_matches('/') == current.path().trim_end_matches('/')
                        && url.query_pairs().any(|(k, v)| k == "hc" && v == "1")
                })
        });
        let pages: Vec<_> = root
            .select(&sel(".ptt a"))
            .filter_map(|a| a.attr("href"))
            .collect();
        return Ok(
            json!({"gallery":g,"previews":previews,"tags":tags,"comments":comments,"has_more_comments":has_more_comments,"related":links,"pages":pages}),
        );
    }
    let mut items = vec![];
    for row in root.select(&sel(".itg tr, .itg > .gl1t, .itg > .gl1e, .id1 tr")) {
        let Some(mut g) = row
            .select(&sel("a[href]"))
            .find_map(|a| gallery(a.attr("href")?, base))
        else {
            continue;
        };
        g["title"] = json!(field(row, ".glink").unwrap_or_default());
        g["category"] = json!(field(row, ".cn,.cs"));
        g["cover"] = json!(
            row.select(&sel("img"))
                .find_map(|e| e.attr("data-src").or_else(|| e.attr("src")))
        );
        g["uploader"] = json!(field(row, "a[href*='/uploader/']"));
        g["tags"] = json!(
            row.select(&sel(".gt,.gtl,.gtw"))
                .map(txt)
                .collect::<Vec<_>>()
        );
        items.push(g);
    }
    if items.is_empty() && !html.contains("No hits found") && !html.contains("No results") {
        return Err(if base == EX { "denied" } else { "parse" });
    }
    Ok(
        json!({"items":items,"next":link(root,"#dnext").or_else(||root.select(&sel(".ptt a")).find(|a|txt(*a)==">").and_then(|a|a.attr("href")).map(str::to_owned)),"previous":link(root,"#dprev")}),
    )
}
fn style_url(s: &str) -> Option<&str> {
    Some(
        s.split_once("url(")?
            .1
            .split_once(')')?
            .0
            .trim_matches(['\'', '"', ' ']),
    )
}
fn search(v: &V, base: &str) -> R<Url> {
    let mut u = same("", base)?;
    let mut q = string(v, "query").trim().to_owned();
    if q.contains(|c: char| !c.is_ascii()) {
        if let Some((_, tag)) = tags::matches(v, &q)
            .into_iter()
            .find(|(name, _)| name == &q)
        {
            q = tag
        }
    }
    if let (Ok(min), Ok(max)) = (
        string(v, "min").parse::<u32>(),
        string(v, "max").parse::<u32>(),
    ) {
        if min > max {
            return Err("range");
        }
    }
    if string(v, "rating")
        .parse::<u32>()
        .is_ok_and(|n| !(1..=5).contains(&n))
    {
        return Err("range");
    }
    let lang = string(v, "language");
    if !lang.is_empty() {
        q.push_str(&format!(" language:{lang}$"))
    }
    if !q.is_empty() {
        u.query_pairs_mut().append_pair("f_search", q.trim());
    }
    for (name, key) in [
        ("exclude", "f_cats"),
        ("min", "f_spf"),
        ("max", "f_spt"),
        ("rating", "f_srdd"),
    ] {
        if let Ok(n) = string(v, name).parse::<u32>() {
            if name == "rating" {
                u.query_pairs_mut().append_pair("f_sr", "on");
            }
            u.query_pairs_mut().append_pair(key, &n.to_string());
        }
    }
    Ok(u)
}

const TAGS: &[(&str, &str)] = &[
    ("中文", "language:chinese"),
    ("日文", "language:japanese"),
    ("英文", "language:english"),
    ("全彩", "other:full color"),
    ("翻译", "language:translated"),
    ("原作", "parody:original"),
    ("作者", "artist:"),
    ("角色", "character:"),
    ("社团", "group:"),
    ("系列", "parody:"),
];
fn metadata(items: &mut [V], rows: &[V]) {
    for g in items {
        if let Some(m) = rows
            .iter()
            .find(|r| r["gid"] == g["gid"] && r.get("error").is_none())
        {
            for (a, b) in [
                ("rating", "rating"),
                ("uploader", "uploader"),
                ("category", "category"),
                ("tags", "tags"),
                ("thumb", "cover"),
            ] {
                if !m[a].is_null() {
                    g[b] = m[a].clone()
                }
            }
            g["page_count"] = json!(
                m["filecount"]
                    .as_str()
                    .and_then(|n| n.parse::<u32>().ok())
                    .or_else(|| m["filecount"].as_u64().map(|n| n as u32))
            );
        }
    }
}
fn searches(v: &V) -> rusqlite::Result<V> {
    let db = crate::storage::open(std::path::Path::new(string(v, "database")))?;
    let owner = string(v, "session").split(';').next().unwrap_or("");
    let site = format!("{}:{}", string(v, "site"), string(v, "kind"));
    let q = string(v, "entry");
    match string(v, "action") {
        "swap" => {
            let tx = db.unchecked_transaction()?;
            let prev = string(v, "previous");
            let rank = |key: &str| {
                tx.query_row(
                    "SELECT used_at FROM search WHERE owner=? AND site=? AND query=?",
                    [owner, &site, key],
                    |r| r.get::<_, i64>(0),
                )
            };
            let (a, b) = (rank(q)?, rank(prev)?);
            tx.execute("UPDATE search SET used_at=CASE query WHEN ?3 THEN ?5 ELSE ?6 END WHERE owner=?1 AND site=?2 AND query IN (?3,?4)",rusqlite::params![owner,site,q,prev,b,a])?;
            tx.commit()?;
        }
        "update" if !q.is_empty() => {
            db.execute(
                "UPDATE OR REPLACE search SET query=? WHERE owner=? AND site=? AND query=?",
                [q, owner, &site, string(v, "previous")],
            )?;
        }
        "delete" => {
            db.execute(
                "DELETE FROM search WHERE owner=? AND site=? AND query=?",
                [owner, &site, q],
            )?;
        }
        "clear" => {
            db.execute(
                "DELETE FROM search WHERE owner=? AND site=?",
                [owner, &site],
            )?;
        }
        "save" if !q.is_empty() => {
            db.execute("INSERT OR REPLACE INTO search VALUES(?1,?2,?3,(SELECT coalesce(max(used_at),0)+1 FROM search))",[owner,&site,q])?;
        }
        _ => (),
    }
    let mut stmt =
        db.prepare("SELECT query FROM search WHERE owner=? AND site=? ORDER BY used_at DESC")?;
    let rows = stmt
        .query_map([owner, &site], |r| r.get::<_, String>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(json!({"items":rows}))
}

fn read(v: &V, op: &str) -> R<V> {
    let base = if v["site"] == "ex" { EX } else { EH };
    if matches!(op, "step" | "ack" | "cache" | "library") {
        return library::run(v, op);
    }
    if op == "network" {
        let mut builder=Client::builder().redirect(Policy::none()).timeout(Duration::from_secs(string(v,"timeout").parse::<u64>().unwrap_or(18).clamp(5,90))).connect_timeout(Duration::from_secs(7)).user_agent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36");
        let proxy = string(v, "proxy");
        if !proxy.is_empty() {
            let u = Url::parse(proxy).map_err(|_| "network")?;
            if !u.username().is_empty() || u.password().is_some() {
                return Err("network");
            }
            builder = builder.proxy(reqwest::Proxy::all(proxy).map_err(|_| "network")?);
        }
        *HTTP.lock().unwrap() = builder.build().map_err(|_| "network")?;
        return Ok(json!({}));
    }
    let raw = string(v, "session");
    let cookie = if raw.is_empty() {
        String::new()
    } else {
        session(raw)?
    };
    if matches!(
        op,
        "preview_batch" | "reader" | "focus" | "preload" | "quota" | "stop"
    ) {
        return pages::request(v, op, base, &cookie);
    }
    if op == "remote" {
        if cookie.is_empty() {
            return Err("guest");
        }
        let g = gallery(string(v, "book"), base).ok_or("invalid_link")?;
        let url = format!(
            "{base}gallerypopups.php?gid={}&t={}&act=addfav",
            g["gid"],
            string(&g, "token")
        );
        let get = || checked(client().get(&url).header("Cookie", &cookie).send()).and_then(body);
        let first = get()?;
        let text = String::from_utf8_lossy(&first);
        let doc = Html::parse_document(&text);
        let cat = string(v, "category");
        let note = field(doc.root_element(), "textarea").unwrap_or_default();
        if !cat.is_empty() {
            if !text.contains("favcat")
                || !(cat == "favdel" || cat.parse::<u8>().is_ok_and(|i| i < 10))
            {
                return Err("parse");
            }
            checked(
                client()
                    .post(&url)
                    .header("Cookie", &cookie)
                    .header("Referer", &url)
                    .form(&[
                        ("favcat", cat),
                        ("favnote", note.as_str()),
                        ("submit", "Apply Changes"),
                        ("update", "1"),
                    ])
                    .send(),
            )?;
            let mut refresh = v.clone();
            refresh["category"] = json!("");
            let confirmed = read(&refresh, op)?;
            let actual = string(&confirmed, "current");
            if (cat == "favdel" && !actual.is_empty() && actual != "favdel")
                || (cat != "favdel" && actual != cat)
            {
                return Err("favorite_conflict");
            }
            return Ok(confirmed);
        }
        if !text.contains("favcat") {
            return Err("unverified");
        }
        let names: Vec<_> = doc.select(&sel(".fp,.favname")).map(txt).collect();
        let current = doc
            .select(&sel("input[name=favcat][checked]"))
            .next()
            .and_then(|e| e.attr("value"));
        return Ok(json!({"names":names,"current":current}));
    }
    if op == "searches" {
        return searches(v).map_err(|_| "storage");
    }
    if op == "signin" {
        return auth::signin(v);
    }
    if op == "web" {
        return Ok(json!({"session":session(raw)?}));
    }
    if op == "dictionary" {
        return tags::update(v);
    }
    if op == "suggest" {
        return Ok(json!({"items":tags::matches(v,&string(v,"query").to_lowercase())}));
    }
    if op == "link" {
        let url = string(v, "url");
        if !url.starts_with("https://") {
            return Err("invalid_link");
        }
        return gallery(url, EH)
            .or_else(|| gallery(url, EX))
            .ok_or("invalid_link");
    }
    if op == "image" && string(v, "url").starts_with("local:") {
        return library::thumb(v, string(v, "url"));
    }
    if op == "image" {
        let u = Url::parse(string(v, "url")).map_err(|_| "invalid_link")?;
        if u.scheme() != "https"
            || !u.host_str().is_some_and(|h| {
                ["ehgt.org", "hath.network", "exhentai.org", "e-hentai.org"]
                    .iter()
                    .any(|d| h == *d || h.ends_with(&format!(".{d}")))
            })
        {
            return Err("invalid_link");
        }
        let mut req = client().get(u.clone()).header("Referer", base);
        if u.as_str().starts_with(base) {
            req = req.header("Cookie", cookie)
        }
        let r = checked(req.send())?;
        if !r
            .headers()
            .get("content-type")
            .is_some_and(|h| h.as_bytes().starts_with(b"image/"))
        {
            return Err("parse");
        }
        return Ok(json!({"bytes":STANDARD.encode(body(r)?)}));
    }
    if op == "validate" || op == "check_ex" {
        if cookie.is_empty() {
            return Err("guest");
        }
        let ex = op == "check_ex";
        let url = if ex {
            "https://exhentai.org/uconfig.php"
        } else {
            "https://e-hentai.org/home.php"
        };
        let response = client()
            .get(url)
            .header("Cookie", cookie)
            .send()
            .map_err(|_| "network")?;
        if !ex && response.status().as_u16() == 403 {
            return Err("unverified");
        }
        let bytes = body(checked(Ok(response))?)?;
        let html = String::from_utf8_lossy(&bytes);
        if !ex {
            return validate_home(&html);
        }
        let doc = Html::parse_document(&html);
        if doc.select(&sel("form input[name=apply], form input[name=uh], form input[name=dm], form select[name=dm]")).next().is_none(){return Err("denied")}
        return Ok(json!({"valid":true}));
    }
    if base == EX && cookie.is_empty() {
        return Err("guest");
    }
    let target = string(v, "url");
    let u = if target.is_empty() {
        match string(v, "channel") {
            "popular" => same("popular", base)?,
            "top" => same(&format!("toplist.php?tl={}", string(v, "rank")), base)?,
            "favorites" => same("favorites.php", base)?,
            _ => search(v, base)?,
        }
    } else {
        same(target, base)?
    };
    let detail = if op == "detail" {
        Some(gallery(u.as_str(), base).ok_or("invalid_link")?)
    } else {
        None
    };
    let r = checked(client().get(u).header("Cookie", &cookie).send())?;
    if r.headers()
        .get("content-type")
        .is_some_and(|h| h.as_bytes().starts_with(b"image"))
    {
        return Err("denied");
    }
    let bytes = body(r)?;
    let mut result = parse(&String::from_utf8_lossy(&bytes), base, detail)?;
    if let Some(items) = result["items"].as_array_mut() {
        for chunk in items.chunks_mut(25) {
            let ids: Vec<_> = chunk
                .iter()
                .map(|g| json!([g["gid"], g["token"]]))
                .collect();
            let api = if base == EH {
                "https://api.e-hentai.org/api.php"
            } else {
                "https://exhentai.org/api.php"
            };
            if let Ok(r) = checked(
                client()
                    .post(api)
                    .timeout(Duration::from_secs(6))
                    .header("Cookie", &cookie)
                    .header("Referer", base)
                    .json(&json!({"method":"gdata","gidlist":ids,"namespace":1}))
                    .send(),
            ) {
                if let Ok(m) = r.json::<V>() {
                    if let Some(rows) = m["gmetadata"].as_array() {
                        metadata(chunk, rows)
                    }
                }
            }
        }
        let block = string(v, "block").to_lowercase();
        if !block.is_empty() {
            items.retain(|g| {
                !["title", "uploader", "tags", "category"].iter().any(|k| {
                    block
                        .lines()
                        .map(str::trim)
                        .filter(|b| !b.is_empty() && !b.starts_with('#'))
                        .any(|b| g[k].to_string().to_lowercase().contains(b))
                })
            })
        }
    }
    Ok(result)
}

type Flight = Arc<OnceLock<R<V>>>;
static ACTIVE: LazyLock<Mutex<HashMap<String, Flight>>> = LazyLock::new(Default::default);
pub fn dispatch(v: &V) -> V {
    let op = string(v, "op");
    let out = if matches!(op, "image" | "list" | "detail") {
        let key = v.to_string();
        let flight = ACTIVE
            .lock()
            .unwrap()
            .entry(key.clone())
            .or_default()
            .clone();
        let r = flight.get_or_init(|| read(v, op)).clone();
        let mut active = ACTIVE.lock().unwrap();
        if active.get(&key).is_some_and(|f| Arc::ptr_eq(f, &flight)) {
            active.remove(&key);
        }
        r
    } else {
        read(v, op)
    };
    match out {
        Ok(data) => json!({"data":data}),
        Err(error) => json!({"error":error}),
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn check() {
        assert!(validate_home("<div class='homebox'></div>").is_ok());
        assert_eq!(validate_home("<input name=PassWord>"), Err("login"));
        assert_eq!(validate_home("Service unavailable"), Err("unverified"));
        assert_eq!(read(&json!({}), "check_ex"), Err("guest"));
        assert_eq!(search(&json!({"min":"9","max":"2"}), EH), Err("range"));
        assert_eq!(search(&json!({"rating":"9"}), EH), Err("range"));
        assert!(same("//example.com/", EH).is_err());
        assert!(gallery("https://exhentai.org/g/1/ab/", EH).is_none());
        assert_eq!(parse("<input name='PassWord'>", EH, None), Err("login"));
        assert_eq!(
            parse("You have exceeded your image limit", EX, None),
            Err("limit")
        );
        assert_eq!(parse("", EX, None), Err("denied"));
        assert_eq!(parse("bad", EH, None), Err("parse"));
        assert!(session("ipb_member_id=11").is_err());
        let mut list = vec![json!({"gid":2}), json!({"gid":1})];
        metadata(&mut list, &[json!({"gid":1,"filecount":"33"})]);
        assert_eq!(list[1]["page_count"], 33);
        assert!(list[0]["page_count"].is_null());
    }
    #[test]
    fn preview() {
        let d = parse(
            r#"<div id="gn">test</div><div id="gdt"><a href="/s/aa/1-41"></a></div>"#,
            EX,
            gallery("/g/1/b/", EX),
        )
        .unwrap();
        assert_eq!(d["previews"][0]["index"], 40);
    }
    #[test]
    fn saved_queries() {
        let dir = tempfile::tempdir().unwrap();
        let mut v = json!({"database":dir.path().join("s.db"),"site":"eh","kind":"quick","action":"save","entry":"a"});
        searches(&v).unwrap();
        v["action"] = json!("update");
        v["previous"] = json!("a");
        v["entry"] = json!("b");
        assert_eq!(searches(&v).unwrap()["items"], json!(["b"]));
        v["action"] = json!("list");
        v["site"] = json!("ex");
        assert_eq!(searches(&v).unwrap()["items"], json!([]));
        assert_eq!(read(&v, "list"), Err("guest"));
    }
    #[test]
    #[ignore]
    fn live() {
        let data = read(&json!({}), "list").unwrap();
        let item = &data["items"][0];
        assert!(item["url"].is_string());
        let d = read(item, "detail").unwrap();
        assert!(!d["previews"].as_array().unwrap().is_empty());
        assert!(d["previews"][0]["thumbnail"].is_string());
        for url in [&item["cover"], &d["previews"][0]["thumbnail"]] {
            assert!(read(&json!({"url":url}), "image").unwrap()["bytes"].is_string());
        }
        assert!(data["next"].is_string());
        let more = read(&json!({"url":data["next"]}), "list").unwrap();
        assert_ne!(more["items"][0]["gid"], item["gid"]);
    }
}

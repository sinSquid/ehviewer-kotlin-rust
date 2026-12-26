use super::*;
use rusqlite::{Connection, params};
use std::{
    fs,
    path::{Path, PathBuf},
};
type Db<T> = rusqlite::Result<T>;
fn open(v: &V) -> Db<Connection> {
    crate::storage::open(Path::new(string(v, "database")))
}
fn owner(v: &V) -> &str {
    string(v, "session").split(';').next().unwrap_or("")
}
fn row_id(db: &Connection, v: &V, g: &V) -> Db<i64> {
    let site = string(v, "site");
    let url = string(g, "url");
    let id =
        gallery(url, if site == "ex" { EX } else { EH }).ok_or(rusqlite::Error::InvalidQuery)?;
    if url != string(&id, "url") {
        return Err(rusqlite::Error::InvalidQuery);
    }
    db.query_row("INSERT INTO gallery(owner,site,gid,token,title,cover) VALUES(?,?,?,?,?,?) ON CONFLICT(owner,site,gid) DO UPDATE SET title=excluded.title,token=excluded.token,cover=coalesce(nullif(excluded.cover,\x27\x27),gallery.cover) RETURNING id",params![owner(v),site,id["gid"].as_i64().ok_or(rusqlite::Error::InvalidQuery)?,string(&id,"token"),string(g,"title"),string(g,"cover").strip_prefix("https://").map(|_|string(g,"cover"))],|r|r.get(0))
}
fn rows(db: &Connection, v: &V) -> Db<Vec<V>> {
    let mut s=db.prepare("SELECT g.id,g.gid,g.title,g.token,h.page,h.viewed_at,f.gallery_id,d.state,d.done,d.total,d.label,d.directory,d.position,g.cover,h.fraction,d.tree,(SELECT count(*) FROM damaged_page WHERE gallery_id=g.id) FROM gallery g LEFT JOIN history h ON g.id=h.gallery_id LEFT JOIN favorite f ON g.id=f.gallery_id LEFT JOIN download d ON g.id=d.gallery_id WHERE g.owner=? AND g.site=? ORDER BY h.viewed_at DESC,g.id DESC")?;
    let site = string(v, "site");
    let mut marks = db.prepare("SELECT page FROM bookmark WHERE gallery_id=? ORDER BY page")?;
    let mut entries = vec![];
    let mut cursor = s.query(params![owner(v), site])?;
    while let Some(r) = cursor.next()? {
        let id: i64 = r.get(0)?;
        let pages = marks
            .query_map([id], |r| r.get::<_, i32>(0))?
            .collect::<Db<Vec<_>>>()?;
        let gid: i64 = r.get(1)?;
        let base = if site == "ex" { EX } else { EH };
        let token: String = r.get(3)?;
        entries.push(json!({"damaged":r.get::<_,i64>(16)?,"tree":r.get::<_,Option<String>>(15)?,"fraction":r.get::<_,Option<f64>>(14)?,"cover":r.get::<_,Option<String>>(13)?,"id":id,"gid":gid,"url":format!("{base}g/{gid}/{token}/"),"title":r.get::<_,String>(2)?,"page":r.get::<_,Option<i32>>(4)?,"time":r.get::<_,Option<i64>>(5)?,"favorite":r.get::<_,Option<i64>>(6)?.is_some(),"marks":pages,"state":r.get::<_,Option<String>>(7)?,"done":r.get::<_,Option<i32>>(8)?,"total":r.get::<_,Option<i32>>(9)?,"group":r.get::<_,Option<String>>(10)?,"dir":r.get::<_,Option<String>>(11)?,"position":r.get::<_,Option<i64>>(12)?}));
    }
    Ok(entries)
}
fn mutate(v: &V) -> Db<V> {
    let mut db = open(v)?;
    let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let action = string(v, "action");
    let entry = serde_json::from_str::<V>(string(v, "entry")).unwrap_or_default();
    if action == "import" {
        if entry["format"] != 1 {
            return Err(rusqlite::Error::InvalidQuery);
        }
        for rec in entry["items"]
            .as_array()
            .ok_or(rusqlite::Error::InvalidQuery)?
        {
            let id = row_id(&tx, v, rec)?;
            if let Some(p) = rec["page"].as_i64() {
                tx.execute(
                    "INSERT OR IGNORE INTO history VALUES(?,?,?,?)",
                    params![
                        id,
                        p,
                        rec["time"].as_i64().unwrap_or(0),
                        rec["fraction"].as_f64().unwrap_or(0.).clamp(0., 1.)
                    ],
                )?;
            }
            if rec["favorite"] == true {
                tx.execute("INSERT OR IGNORE INTO favorite VALUES(?)", [id])?;
            }
            for p in rec["marks"]
                .as_array()
                .ok_or(rusqlite::Error::InvalidQuery)?
            {
                tx.execute(
                    "INSERT OR IGNORE INTO bookmark VALUES(?,?)",
                    params![id, p.as_i64().ok_or(rusqlite::Error::InvalidQuery)?],
                )?;
            }
        }
    } else if action == "clear" {
        tx.execute("DELETE FROM history WHERE gallery_id IN (SELECT id FROM gallery WHERE owner=? AND site=?)",params![owner(v),string(v,"site")])?;
    } else if !action.is_empty() && action != "export" {
        let id = row_id(&tx, v, &entry)?;
        let page = string(v, "page").parse::<i32>().unwrap_or(0);
        match action {
            "progress" => {
                tx.execute(
                    "INSERT OR REPLACE INTO history VALUES(?,?,?,?)",
                    params![
                        id,
                        page,
                        std::time::SystemTime::now()
                            .duration_since(std::time::UNIX_EPOCH)
                            .unwrap_or_default()
                            .as_millis() as i64,
                        string(v, "fraction")
                            .parse::<f64>()
                            .ok()
                            .filter(|f| f.is_finite())
                            .unwrap_or(0.)
                            .clamp(0., 1.)
                    ],
                )?;
            }
            "reset" => {
                tx.execute("DELETE FROM history WHERE gallery_id=?", [id])?;
            }
            "mark" => {
                tx.execute(
                    "INSERT OR IGNORE INTO bookmark VALUES(?,?)",
                    [id, page as i64],
                )?;
            }
            "unmark" => {
                tx.execute(
                    "DELETE FROM bookmark WHERE gallery_id=? AND page=?",
                    [id, page as i64],
                )?;
            }
            "favorite" => {
                tx.execute("INSERT OR IGNORE INTO favorite VALUES(?)", [id])?;
            }
            "unfavorite" => {
                tx.execute("DELETE FROM favorite WHERE gallery_id=?", [id])?;
            }
            "documents" => {
                let mut stmt = tx.prepare(
                    "SELECT page,uri,digest FROM document_page WHERE gallery_id=? ORDER BY page",
                )?;
                let pages=stmt.query_map([id],|r|Ok(json!({"index":r.get::<_,usize>(0)?,"uri":r.get::<_,String>(1)?,"digest":r.get::<_,String>(2)?})))?.collect::<Db<Vec<_>>>()?;
                return Ok(json!({"items":pages}));
            }
            "migrate" => {
                let pages: V = serde_json::from_str(string(v, "pages"))
                    .map_err(|_| rusqlite::Error::InvalidQuery)?;
                let n: usize = tx.query_row(
                    "SELECT total FROM download WHERE gallery_id=? AND state='complete'",
                    [id],
                    |r| r.get(0),
                )?;
                let pages = pages
                    .as_array()
                    .filter(|a| a.len() == n)
                    .ok_or(rusqlite::Error::InvalidQuery)?;
                for (index, p) in pages.iter().enumerate() {
                    save_document(&tx, id, index, p)?;
                }
                tx.execute(
                    "UPDATE download SET tree=? WHERE gallery_id=?",
                    params![string(v, "tree"), id],
                )?;
            }
            "enqueue" => {
                let detail: V = serde_json::from_str(string(v, "detail"))
                    .map_err(|_| rusqlite::Error::InvalidQuery)?;
                let n = detail["gallery"]["page_count"]
                    .as_i64()
                    .filter(|n| *n > 0)
                    .ok_or(rusqlite::Error::InvalidQuery)?;
                let dir = Path::new(string(v, "database"))
                    .parent()
                    .unwrap()
                    .join("offline")
                    .join(
                        string(v, "folder")
                            .chars()
                            .filter(|c| c.is_alphanumeric())
                            .collect::<String>(),
                    )
                    .join(id.to_string());
                tx.execute("INSERT INTO download(gallery_id,state,directory,total,detail,tree) VALUES(?,'queued',?,?,?,?) ON CONFLICT(gallery_id) DO UPDATE SET state='queued' WHERE download.state IN ('cancelled','failed','blocked','login','limit','paused')",params![id,dir.to_string_lossy(),n,detail.to_string(),string(v,"tree")])?;
            }
            "pause" | "cancel" | "resume" | "repair" => {
                tx.execute(
                    "UPDATE download SET state=?1,done=CASE WHEN ?3='repair' THEN COALESCE((SELECT min(page) FROM damaged_page WHERE gallery_id=?2),0) ELSE done END WHERE gallery_id=?2 AND (
                        (?3='pause' AND state IN ('queued','running')) OR
                        (?3='cancel' AND state IN ('queued','running','paused','failed','blocked','login','limit')) OR
                        (?3='resume' AND state IN ('paused','cancelled','failed','blocked','login','limit')) OR
                        (?3='repair' AND state='complete'))",
                    params![
                        match action {
                            "pause" => "paused",
                            "cancel" => "cancelled",
                            _ => "queued",
                        },
                        id, action
                    ],
                )?;
            }
            "rename_group" | "promote_group" => {
                let old = string(&entry, "group");
                if !old.is_empty() {
                    let sql = if action == "rename_group" {
                        "UPDATE download SET label=?1 WHERE label=?2 AND gallery_id IN (SELECT id FROM gallery WHERE owner=?3 AND site=?4)"
                    } else {
                        "UPDATE download SET position=(SELECT max(position)+1 FROM download) WHERE label=?2 AND gallery_id IN (SELECT id FROM gallery WHERE owner=?3 AND site=?4)"
                    };
                    tx.execute(
                        sql,
                        params![string(v, "label"), old, owner(v), string(v, "site")],
                    )?;
                }
            }
            "group" => {
                tx.execute(
                    "UPDATE download SET label=? WHERE gallery_id=?",
                    params![string(v, "label"), id],
                )?;
            }
            "pin" => {
                tx.execute("UPDATE download SET position=(SELECT max(position)+1 FROM download) WHERE gallery_id=?",[id])?;
            }
            "forget" | "delete" => {
                if action == "delete" {
                    let dir: String = tx.query_row(
                        "SELECT directory FROM download WHERE gallery_id=?",
                        [id],
                        |r| r.get(0),
                    )?;
                    if Path::new(&dir).exists() {
                        fs::remove_dir_all(dir)
                            .map_err(|_| rusqlite::Error::InvalidPath(PathBuf::new()))?;
                    }
                }
                tx.execute("DELETE FROM download WHERE gallery_id=?", [id])?;
            }
            "offline" => {
                let text: String = tx.query_row(
                    "SELECT detail FROM download WHERE gallery_id=?",
                    [id],
                    |r| r.get(0),
                )?;
                let mut data: V =
                    serde_json::from_str(&text).map_err(|_| rusqlite::Error::InvalidQuery)?;
                let n: usize =
                    tx.query_row("SELECT total FROM download WHERE gallery_id=?", [id], |r| {
                        r.get(0)
                    })?;
                data["offline"] = json!(true);
                data["downloadId"] = json!(id);
                data["tree"] = json!(tx.query_row("SELECT tree FROM download WHERE gallery_id=?",[id],|r|r.get::<_,String>(0))?);
                data["pages"] = json!([]);
                data["gallery"]["cover"] = json!(format!("local:{id}:0"));
                data["previews"] = V::Array(
                    (0..n.min(10000))
                        .map(|i| json!({"index":i,"thumbnail":format!("local:{id}:{i}")}))
                        .collect(),
                );
                return Ok(data);
            }
            _ => return Err(rusqlite::Error::InvalidQuery),
        }
    }
    tx.commit()?;
    if action == "progress" {
        return Ok(json!({}));
    }
    let mut data = rows(&db, v)?;
    if action == "export" {
        for row in &mut data {
            row.as_object_mut().unwrap().retain(|k, _| {
                matches!(
                    k.as_str(),
                    "url" | "title" | "page" | "time" | "fraction" | "favorite" | "marks"
                )
            });
        }
    }
    Ok(json!({"format":1,"items":data}))
}
fn save_document(db: &Connection, id: i64, index: usize, p: &V) -> Db<()> {
    let uri = string(p, "uri");
    let digest = string(p, "digest");
    if !uri.starts_with("content://") || digest.is_empty() {
        return Err(rusqlite::Error::InvalidQuery);
    }
    db.execute(
        "INSERT OR REPLACE INTO document_page VALUES(?,?,?,?)",
        params![id, index, uri, digest],
    )?;
    Ok(())
}
fn document(db: &Connection, v: &V, id: i64, index: usize, by_gid: bool) -> Option<String> {
    db.query_row("SELECT uri FROM document_page p JOIN gallery g ON g.id=p.gallery_id WHERE g.owner=? AND g.site=? AND (CASE WHEN ? THEN g.gid ELSE g.id END)=? AND p.page=?",params![owner(v),string(v,"site"),by_gid,id,index],|r|r.get(0)).ok()
}
pub(super) fn thumb(v: &V, url: &str) -> R<V> {
    let mut parts = url.split(':').skip(1);
    let id = parts
        .next()
        .and_then(|n| n.parse::<i64>().ok())
        .ok_or("parse")?;
    let index = parts
        .next()
        .and_then(|n| n.parse::<usize>().ok())
        .ok_or("parse")?;
    let db = open(v).map_err(|_| "storage")?;
    if let Some(uri) = document(&db, v, id, index, false) {
        return Ok(json!({"path":uri}));
    }
    let dir:String=db.query_row("SELECT directory FROM download JOIN gallery ON gallery.id=gallery_id WHERE owner=? AND site=? AND gallery_id=?",params![owner(v),string(v,"site"),id],|r|r.get(0)).map_err(|_|"missing")?;
    Ok(json!({"path":PathBuf::from(dir).join(index.to_string())}))
}
pub(super) fn offline(v: &V, gid: u64, index: usize) -> Option<PathBuf> {
    let db = open(v).ok()?;
    if let Some(uri) = document(&db, v, gid as i64, index, true) {
        return Some(uri.into());
    }
    let dir:String=db.query_row("SELECT directory FROM download JOIN gallery ON gallery.id=download.gallery_id WHERE owner=? AND site=? AND gid=?",params![owner(v),string(v,"site"),gid],|r|r.get(0)).ok()?;
    let p = PathBuf::from(dir).join(index.to_string());
    p.is_file().then_some(p)
}

fn valid_image(p: &Path) -> bool {
    let Ok(reader) = image::ImageReader::open(p) else {
        return false;
    };
    let Ok(mut reader) = reader.with_guessed_format() else {
        return false;
    };
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(96 * 1024 * 1024);
    reader.limits(limits);
    reader.decode().is_ok()
}
// Recheck the same download and document identity after reading outside the DB lock.
fn audit_page(v: &V) -> Db<V> {
    let mut db = open(v)?;
    let id = string(v, "id").parse::<i64>().map_err(|_|rusqlite::Error::InvalidQuery)?;
    let page = string(v, "index").parse::<usize>().map_err(|_|rusqlite::Error::InvalidQuery)?;
    let row: (String, String, Option<String>, Option<String>) = db.query_row(
        "SELECT d.directory,d.tree,p.uri,p.digest FROM download d JOIN gallery g ON g.id=d.gallery_id
         LEFT JOIN document_page p ON p.gallery_id=d.gallery_id AND p.page=?1
         WHERE d.gallery_id=?2 AND g.owner=?3 AND g.site=?4 AND d.state='complete' AND d.total>?1",
        params![page,id,owner(v),string(v,"site")], |r|Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?)))?;
    let (directory,tree,uri,digest) = row;
    let valid = if tree.is_empty() {
        valid_image(&Path::new(&directory).join(page.to_string()))
    } else {
        if uri.as_deref().unwrap_or("") != string(v,"uri") {return Ok(json!({"changed":true}));}
        digest.is_some_and(|d| !d.is_empty() && d == string(v,"digest"))
    };
    let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let current: bool = tx.query_row("SELECT EXISTS(SELECT 1 FROM download d JOIN gallery g ON d.gallery_id=g.id
        LEFT JOIN document_page p ON p.gallery_id=d.gallery_id AND p.page=?1
        WHERE g.id=?2 AND g.owner=?3 AND g.site=?4 AND d.state='complete' AND d.directory=?5 AND d.tree=?6
        AND COALESCE(p.uri,'')=?7)",params![page,id,owner(v),string(v,"site"),directory,tree,uri.unwrap_or_default()],|r|r.get(0))?;
    if !current {return Ok(json!({"changed":true}));}
    if valid {
        tx.execute("DELETE FROM damaged_page WHERE gallery_id=? AND page=?",params![id,page])?;
    } else {
        tx.execute("INSERT OR IGNORE INTO damaged_page VALUES(?,?)",params![id,page])?;
    }
    tx.commit()?;
    Ok(json!({"valid":valid}))
}

fn step(v: &V) -> R<V> {
    if super::pages::foreground_busy() {
        return Ok(json!({"idle":false,"state":"waiting"}));
    }
    let mut db = open(v).map_err(|_| "storage")?;
    let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate).map_err(|_| "storage")?;
    let record = tx.query_row(
        "SELECT gallery_id,directory,detail,total,done,tree,gid FROM download JOIN gallery ON gallery.id=gallery_id
         WHERE state IN ('queued','running') AND owner=? AND site=?
         ORDER BY state='running' DESC, position DESC, gallery_id LIMIT 1",
        params![owner(v), string(v, "site")], |r| {
        Ok((
            r.get::<_, i64>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, String>(2)?,
            r.get::<_, usize>(3)?,
            r.get::<_, usize>(4)?,
            r.get::<_, String>(5)?,
            r.get::<_, i64>(6)?,
        ))
    });
    let (id, dir, raw, n, done, tree, gid) = match record {
        Ok(row) => row,
        Err(rusqlite::Error::QueryReturnedNoRows) => return Ok(json!({"idle":true})),
        _ => return Err("storage"),
    };
    tx.execute("UPDATE download SET state='running' WHERE gallery_id=?", [id]).map_err(|_| "storage")?;
    tx.commit().map_err(|_| "storage")?;
    let dir = PathBuf::from(dir);
    let external = !tree.is_empty();
    let mut i = done;
    let mut source = None;
    if i >= n || !external && i > 0 && !dir.join((i - 1).to_string()).is_file() {
        i = 0
    }
    while !external && i < n && valid_image(&dir.join(i.to_string())) {
        i += 1;
    }
    if external && string(v, "repair") != format!("{id}/{i}") {
        if let Ok((uri, digest)) = db.query_row(
            "SELECT uri,digest FROM document_page WHERE gallery_id=? AND page=?",
            params![id, i],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
        ) {
            return Ok(json!({"tree":tree,"id":id,"gid":gid,"index":i,"uri":uri,"digest":digest}));
        }
    }
    let mut fetch = || -> R<()> {
        if i == n {
            return Ok(());
        }
        let d: V = serde_json::from_str(&raw).map_err(|_| "storage")?;
        let mut q = v.clone();
        q["book"] = d["gallery"]["url"].clone();
        q["index"] = json!(i.to_string());
        q["count"] = json!(n.to_string());
        q["previews"] = json!(d["previews"].to_string());
        q["downloading"] = json!("yes");
        let result = read(&q, "reader")?;
        let src = string(&result, "path");
        if !valid_image(Path::new(src)) {
            // Replace a corrupt shared file atomically, without unlinking another reader's source.
            q["retry"] = json!("yes");
            let fresh = read(&q, "reader")?;
            if !valid_image(Path::new(string(&fresh, "path"))) {
                return Err("parse");
            }
        }
        source = Some(src.to_owned());
        Ok(())
    };
    let mut result = fetch();
    let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate).map_err(|_| "storage")?;
    let still_running = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM download WHERE gallery_id=? AND state='running' AND done=?)",
        params![id, done], |r| r.get::<_, bool>(0),
    ).map_err(|_| "storage")?;
    if !still_running {
        return Ok(json!({"state":"waiting"}));
    }
    if let Some(src) = source {
        if external {
            return Ok(json!({"tree":tree,"id":id,"gid":gid,"index":i,"source":src}));
        }
        let tmp = dir.join("page.tmp");
        result = fs::create_dir_all(&dir)
            .and_then(|_| fs::copy(src, &tmp))
            .and_then(|_| fs::rename(tmp, dir.join(i.to_string())))
            .map_err(|_| "storage");
    }
    if result.is_ok() && !external {
        tx.execute("DELETE FROM damaged_page WHERE gallery_id=? AND page<=?",params![id,i]).map_err(|_|"storage")?;
    }
    let completed = if result.is_ok() { (i + 1).min(n) } else { i };
    let status = match result {
        Err("limit" | "rate_limited") => "limit",
        Err("guest" | "login") => "login",
        Err("denied") => "blocked",
        Err(_) => "failed",
        Ok(_) if completed == n => "complete",
        _ => "running",
    };
    tx.execute("UPDATE download SET done=?,state=? WHERE gallery_id=?", params![completed, status, id])
        .map_err(|_| "storage")?;
    tx.commit().map_err(|_| "storage")?;
    Ok(json!({"id":id,"idle":matches!(status, "login" | "limit"),"state":status}))
}

fn acknowledge(v: &V) -> Db<V> {
    let mut db = open(v)?;
    let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let page: V =
        serde_json::from_str(string(v, "result")).map_err(|_| rusqlite::Error::InvalidQuery)?;
    let id = page["id"].as_i64().ok_or(rusqlite::Error::InvalidQuery)?;
    let i = page["index"]
        .as_u64()
        .ok_or(rusqlite::Error::InvalidQuery)? as usize;
    let failed = page["failed"] == true;
    let changed=tx.execute("UPDATE download SET state=CASE WHEN ?1 THEN 'failed' WHEN done+1=total THEN 'complete' ELSE 'running' END, done=done+(NOT ?1) WHERE gallery_id=?2 AND done=?3 AND state='running' AND tree=?4 AND gallery_id IN(SELECT id FROM gallery WHERE owner=?5 AND site=?6)",params![failed,id,i,string(&page,"tree"),owner(v),string(v,"site")])?;
    if changed == 1 && !failed {
        save_document(&tx, id, i, &page)?;
        tx.execute("DELETE FROM damaged_page WHERE gallery_id=? AND page=?",params![id,i])?;
    }
    tx.commit()?;
    Ok(json!({"accepted":changed==1}))
}
pub(super) fn run(v: &V, op: &str) -> R<V> {
    match op {
        "audit_page" => audit_page(v).map_err(|_|"storage"),
        "queue_pending" => {
            let db=open(v).map_err(|_|"storage")?;
            let pending:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM download d JOIN gallery g ON g.id=d.gallery_id
                WHERE g.owner=? AND g.site=? AND d.state IN ('queued','running'))",
                params![owner(v),string(v,"site")], |r|r.get(0)).map_err(|_|"storage")?;
            Ok(json!({"pending":pending}))
        }
        "library" => mutate(v).map_err(|_| "storage"),
        "step" => step(v),
        "ack" => acknowledge(v).map_err(|_| "storage"),
        "cache" => image_cache::manage(v, false),
        _ => Err("invalid_request"),
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn external_commit_requires_current_job() {
        let dir = tempfile::tempdir().unwrap();
        let book = json!({"url":"https://e-hentai.org/g/2/ab/","title":"test","page_count":1});
        let mut v = json!({"database":dir.path().join("test.db"),"site":"eh","action":"enqueue","tree":"content://test/tree","entry":book.to_string(),"detail":json!({"gallery":book}).to_string()});
        let mut result = mutate(&v).unwrap()["items"][0].clone();
        result["index"] = json!(0);
        result["uri"] = json!("content://test/0");
        result["digest"] = json!("digest");
        v["result"] = json!(result.to_string());
        let db = open(&v).unwrap();
        db.execute("UPDATE download SET state='running'", []).unwrap();
        v["action"] = json!("pause");
        mutate(&v).unwrap();
        assert_eq!(acknowledge(&v).unwrap()["accepted"], false);
        v["action"] = json!("resume");
        mutate(&v).unwrap();
        assert_eq!(acknowledge(&v).unwrap()["accepted"], false);
        db.execute("UPDATE download SET state='running'", []).unwrap();
        assert_eq!(acknowledge(&v).unwrap()["accepted"], true);
        assert_eq!(acknowledge(&v).unwrap()["accepted"], false);
        for action in ["cancel", "pause", "resume", "enqueue"] {
            v["action"] = json!(action);
            let record = mutate(&v).unwrap();
            assert_eq!(record["items"][0]["state"], "complete");
            assert_eq!(record["items"][0]["done"], 1);
        }
        assert_eq!(
            offline(&v, 2, 0).unwrap(),
            PathBuf::from("content://test/0")
        );
        v["session"] = json!("other");
        assert!(offline(&v, 2, 0).is_none());
    }
    #[test]
    fn multiple_bad_pages_and_recovery_are_account_scoped() {
        let tmp=tempfile::tempdir().unwrap();
        let book=json!({"url":"https://e-hentai.org/g/8/ab/","title":"sample","page_count":4});
        let mut v=json!({"database":tmp.path().join("db"),"site":"eh","entry":book.to_string(),"action":"enqueue","detail":json!({"gallery":book}).to_string()});
        let row=mutate(&v).unwrap()["items"][0].clone();
        let dir=PathBuf::from(string(&row,"dir"));
        fs::create_dir_all(&dir).unwrap();
        assert_eq!(run(&v,"queue_pending").unwrap()["pending"], true);
        open(&v).unwrap().execute("UPDATE download SET done=4,state='complete'",[]).unwrap();
        v["id"]=json!(row["id"].to_string());
        for i in 0..4 {
            if i%2==0 { image::RgbImage::new(2,2).save_with_format(dir.join(i.to_string()), image::ImageFormat::Png).unwrap(); }
            v["index"]=json!(i.to_string());
            assert_eq!(audit_page(&v).unwrap()["valid"],i%2==0);
        }
        v["session"]=json!("other");
        assert!(audit_page(&v).is_err());
        v["session"]=json!("");
        v["action"]=json!("repair");
        let after=mutate(&v).unwrap();
        assert_eq!(after["items"][0]["damaged"],2);
        assert_eq!(after["items"][0]["done"],1);
        assert!(audit_page(&v).is_err());
    }

    #[test]
    fn restore_offline() {
        let tmp = tempfile::tempdir().unwrap();
        let book = json!({"url":"https://e-hentai.org/g/9/ab/","title":"sample","page_count":3});
        let mut v = json!({"database":tmp.path().join("db"),"site":"eh","entry":book.to_string(),"action":"enqueue","detail":json!({"gallery":book,"previews":[{"index":1,"url":"https://invalid.example/"}]}).to_string()});
        let queue = mutate(&v).unwrap();
        let dir = PathBuf::from(string(&queue["items"][0], "dir"));
        fs::create_dir_all(&dir).unwrap();
        for i in [0, 2] {
            image::RgbImage::new(2, 2)
                .save_with_format(dir.join(i.to_string()), image::ImageFormat::Png)
                .unwrap()
        }
        fs::write(dir.join("1"), [0u8; 128]).unwrap();
        assert!(!valid_image(&dir.join("1")));
        v["action"] = json!("pause");
        mutate(&v).unwrap();
        assert_eq!(step(&v).unwrap()["idle"], true);
        v["action"] = json!("resume");
        mutate(&v).unwrap();
        assert_eq!(step(&v).unwrap()["state"], "failed");
        image::RgbImage::new(2, 2)
            .save_with_format(dir.join("1"), image::ImageFormat::Png)
            .unwrap();
        mutate(&v).unwrap();
        assert_eq!(step(&v).unwrap()["state"], "complete");
        v["cap"] = json!("0");
        run(&v, "cache").unwrap();
        assert!(offline(&v, 9, 1).unwrap().exists());
        v["action"] = json!("offline");
        let d = mutate(&v).unwrap();
        assert_eq!(d["offline"], true);
        let local = thumb(&v, string(&d["gallery"], "cover")).unwrap();
        assert!(Path::new(string(&local, "path")).is_file());
        v["action"] = json!("forget");
        mutate(&v).unwrap();
        assert!(dir.join("1").exists());
    }
    #[test]
    fn isolated() {
        let tmp = tempfile::tempdir().unwrap();
        let mut v = json!({"database":tmp.path().join("db"),"site":"eh","entry":json!({"url":"https://e-hentai.org/g/1/ab/","title":"test"}).to_string(),"page":"4"});
        for op in ["progress", "mark", "favorite", "export"] {
            v["action"] = json!(op);
            mutate(&v).unwrap();
        }
        let backup = mutate(&v).unwrap();
        v["action"] = json!("clear");
        let rows = mutate(&v).unwrap();
        assert!(rows["items"][0]["page"].is_null());
        assert_eq!(rows["items"][0]["marks"][0], 4);
        v["action"] = json!("import");
        v["entry"] = json!(backup.to_string());
        assert_eq!(mutate(&v).unwrap()["items"][0]["page"], 4);
        assert_eq!(mutate(&v).unwrap()["items"].as_array().unwrap().len(), 1);
        v["action"] = json!("");
        v["session"] = json!("other");
        assert_eq!(mutate(&v).unwrap()["items"], json!([]));
    }
}

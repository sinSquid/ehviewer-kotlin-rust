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
    db.query_row("INSERT INTO gallery(owner,site,gid,token,title,cover) VALUES(?,?,?,?,?,?) ON CONFLICT(owner,site,gid) DO UPDATE SET title=excluded.title,token=excluded.token,cover=coalesce(nullif(excluded.cover,\x27\x27),gallery.cover) RETURNING id",params![owner(v),site,id["gid"].as_i64().ok_or(rusqlite::Error::InvalidQuery)?,string(&id,"token"),string(g,"title"),string(g,"cover")],|r|r.get(0))
}
fn rows(db: &Connection, v: &V) -> Db<Vec<V>> {
    let mut s=db.prepare("SELECT g.id,g.gid,g.title,g.token,h.page,h.viewed_at,f.gallery_id,d.state,d.done,d.total,d.label,d.directory,d.position,g.cover FROM gallery g LEFT JOIN history h ON g.id=h.gallery_id LEFT JOIN favorite f ON g.id=f.gallery_id LEFT JOIN download d ON g.id=d.gallery_id WHERE g.owner=? AND g.site=? ORDER BY h.viewed_at DESC,g.id DESC")?;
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
        entries.push(json!({"cover":r.get::<_,Option<String>>(13)?,"id":id,"gid":gid,"url":format!("{base}g/{gid}/{token}/"),"title":r.get::<_,String>(2)?,"page":r.get::<_,Option<i32>>(4)?,"time":r.get::<_,Option<i64>>(5)?,"favorite":r.get::<_,Option<i64>>(6)?.is_some(),"marks":pages,"state":r.get::<_,Option<String>>(7)?,"done":r.get::<_,Option<i32>>(8)?,"total":r.get::<_,Option<i32>>(9)?,"group":r.get::<_,Option<String>>(10)?,"dir":r.get::<_,Option<String>>(11)?,"position":r.get::<_,Option<i64>>(12)?}));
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
                    "INSERT OR IGNORE INTO history VALUES(?,?,?)",
                    params![id, p, rec["time"].as_i64().unwrap_or(0)],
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
                    "INSERT OR REPLACE INTO history VALUES(?,?,?)",
                    params![
                        id,
                        page,
                        std::time::SystemTime::now()
                            .duration_since(std::time::UNIX_EPOCH)
                            .unwrap_or_default()
                            .as_millis() as i64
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
                tx.execute("INSERT INTO download(gallery_id,state,directory,total,detail) VALUES(?,'queued',?,?,?) ON CONFLICT(gallery_id) DO UPDATE SET state='queued',done=0",params![id,dir.to_string_lossy(),n,detail.to_string()])?;
            }
            "pause" | "cancel" | "resume" => {
                tx.execute(
                    "UPDATE download SET state=?1,done=CASE WHEN ?1=\x27queued\x27 THEN 0 ELSE done END WHERE gallery_id=?2",
                    params![
                        match action {
                            "pause" => "paused",
                            "cancel" => "cancelled",
                            _ => "queued",
                        },
                        id
                    ],
                )?;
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
                return serde_json::from_str(&text).map_err(|_| rusqlite::Error::InvalidQuery);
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
                    "url" | "title" | "page" | "time" | "favorite" | "marks"
                )
            });
        }
    }
    Ok(json!({"format":1,"items":data}))
}
pub(super) fn offline(v: &V, gid: u64, index: usize) -> Option<PathBuf> {
    let db = open(v).ok()?;
    let dir:String=db.query_row("SELECT directory FROM download JOIN gallery ON gallery.id=download.gallery_id WHERE owner=? AND site=? AND gid=?",params![owner(v),string(v,"site"),gid],|r|r.get(0)).ok()?;
    let p = PathBuf::from(dir).join(index.to_string());
    p.is_file().then_some(p)
}

fn step(v: &V) -> R<V> {
    let db = open(v).map_err(|_| "storage")?;
    let mut stmt=db.prepare("SELECT gallery_id,directory,detail,total,done FROM download JOIN gallery ON gallery.id=gallery_id WHERE state='queued' AND owner=? AND site=? ORDER BY position DESC,gallery_id LIMIT 1").map_err(|_|"storage")?;
    let record = stmt.query_row(params![owner(v), string(v, "site")], |r| {
        Ok((
            r.get::<_, i64>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, String>(2)?,
            r.get::<_, usize>(3)?,
            r.get::<_, usize>(4)?,
        ))
    });
    let (id, dir, raw, n, done) = match record {
        Ok(row) => row,
        Err(rusqlite::Error::QueryReturnedNoRows) => return Ok(json!({"idle":true})),
        _ => return Err("storage"),
    };
    let dir = PathBuf::from(dir);
    let mut i = done;
    if i >= n || i > 0 && !dir.join((i - 1).to_string()).is_file() {
        i = 0
    }
    while i < n
        && dir
            .join(i.to_string())
            .metadata()
            .is_ok_and(|m| m.len() > 32)
    {
        i += 1;
    }
    let fetch = || -> R<()> {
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
        fs::create_dir_all(&dir).map_err(|_| "storage")?;
        let tmp = dir.join("page.tmp");
        fs::copy(src, &tmp)
            .and_then(|_| fs::rename(tmp, dir.join(i.to_string())))
            .map_err(|_| "storage")?;
        Ok(())
    };
    let result = fetch();
    let completed = if result.is_ok() { (i + 1).min(n) } else { i };
    let status = match result {
        Err("limit" | "denied" | "login") => "blocked",
        Err(_) => "failed",
        Ok(_) if completed == n => "complete",
        _ => "queued",
    };
    db.execute(
        "UPDATE download SET done=?,state=? WHERE gallery_id=? AND state='queued'",
        params![completed, status, id],
    )
    .map_err(|_| "storage")?;
    Ok(json!({"idle":status=="blocked","state":status}))
}

pub(super) fn run(v: &V, op: &str) -> R<V> {
    match op {
        "library" => mutate(v).map_err(|_| "storage"),
        "step" => step(v),
        "cache" => {
            let root = Path::new(string(v, "database"))
                .parent()
                .ok_or("storage")?
                .join("reading");
            let mut files = vec![];
            for d in fs::read_dir(root).into_iter().flatten().flatten() {
                for f in fs::read_dir(d.path()).into_iter().flatten().flatten() {
                    if f.path().extension().is_none() {
                        if let Ok(m) = f.metadata() {
                            files.push((m.modified().ok(), m.len(), f.path()))
                        }
                    }
                }
            }
            let mut bytes: u64 = files.iter().map(|p| p.1).sum();
            let limit = string(v, "cap").parse::<u64>().unwrap_or(512) * 1024 * 1024;
            files.sort();
            for (_, n, p) in files {
                if bytes <= limit {
                    break;
                }
                if fs::remove_file(p).is_ok() {
                    bytes -= n
                }
            }
            Ok(json!({"mb":bytes/1024/1024}))
        }
        _ => Err("invalid_request"),
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn restore_offline() {
        let tmp = tempfile::tempdir().unwrap();
        let book = json!({"url":"https://e-hentai.org/g/9/ab/","title":"sample","page_count":3});
        let mut v = json!({"database":tmp.path().join("db"),"site":"eh","entry":book.to_string(),"action":"enqueue","detail":json!({"gallery":book,"previews":[]}).to_string()});
        let queue = mutate(&v).unwrap();
        let dir = PathBuf::from(string(&queue["items"][0], "dir"));
        fs::create_dir_all(&dir).unwrap();
        for i in [0, 2] {
            fs::write(dir.join(i.to_string()), [1; 40]).unwrap()
        }
        v["action"] = json!("pause");
        mutate(&v).unwrap();
        assert_eq!(step(&v).unwrap()["idle"], true);
        v["action"] = json!("resume");
        mutate(&v).unwrap();
        assert_eq!(step(&v).unwrap()["state"], "failed");
        fs::write(dir.join("1"), [1; 40]).unwrap();
        mutate(&v).unwrap();
        assert_eq!(step(&v).unwrap()["state"], "complete");
        v["cap"] = json!("0");
        run(&v, "cache").unwrap();
        assert!(offline(&v, 9, 1).unwrap().exists());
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

use super::*;
use std::path::Path;

fn install(db: &mut rusqlite::Connection, data: &V) -> R<usize> {
    if data["version"] != 7 {
        return Err("parse");
    }
    let tx = db.transaction().map_err(|_| "storage")?;
    tx.execute("DELETE FROM translation", [])
        .map_err(|_| "storage")?;
    let mut count = 0;
    {
        let mut stmt = tx
            .prepare("INSERT INTO translation VALUES(?,?)")
            .map_err(|_| "storage")?;
        for section in data["data"].as_array().ok_or("parse")? {
            let ns = section["namespace"].as_str().ok_or("parse")?;
            if ns == "rows" {
                continue;
            }
            let tags = section["data"].as_object().ok_or("parse")?;
            if tags.len() as u64 != section["count"].as_u64().ok_or("parse")? {
                return Err("parse");
            }
            for (key, row) in tags {
                let name = row["name"].as_str().ok_or("parse")?;
                if !name.is_empty() {
                    stmt.execute([&format!("{ns}:{key}"), name])
                        .map_err(|_| "storage")?;
                    count += 1;
                }
            }
        }
    }
    if count == 0 {
        return Err("parse");
    }
    tx.commit().map_err(|_| "storage")?;
    Ok(count)
}
pub fn update(v: &V) -> R<V> {
    let r = checked(
        client()
            .get("https://fastly.jsdelivr.net/gh/EhTagTranslation/DatabaseReleases/db.text.json")
            .timeout(Duration::from_secs(90))
            .send(),
    )?;
    let data: V = serde_json::from_reader(r.take(96 * 1024 * 1024)).map_err(|_| "parse")?;
    let mut db = crate::storage::open(Path::new(string(v, "database"))).map_err(|_| "storage")?;
    Ok(json!({"count":install(&mut db,&data)?,"version":data["head"]["sha"]}))
}
pub fn matches(v: &V, s: &str) -> Vec<(String, String)> {
    let mut rows: Vec<_> = TAGS
        .iter()
        .filter(|(zh, en)| zh.contains(s) || en.contains(s))
        .map(|(a, b)| (a.to_string(), b.to_string()))
        .collect();
    if s.is_empty() || string(v, "database").is_empty() {
        return rows;
    }
    if let Ok(db)=rusqlite::Connection::open_with_flags(string(v,"database"),rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY)
 && let Ok(mut stmt)=db.prepare("SELECT name,tag FROM translation WHERE instr(name,?1)>0 OR instr(tag,?1)>0 ORDER BY name=?1 DESC,length(tag) LIMIT 24")
 && let Ok(iter)=stmt.query_map([s],|r|Ok((r.get::<_,String>(0)?,r.get::<_,String>(1)?))){
 rows.extend(iter.flatten())
 }
    rows
}
#[test]
fn rollback() {
    let mut db = crate::storage::open(Path::new(":memory:")).unwrap();
    let mut d = json!({"version":7,"data":[{"namespace":"language","count":1,"data":{"english":{"name":"英文"}}}]});
    assert_eq!(install(&mut db, &d), Ok(1));
    d["data"][0]["count"] = json!(2);
    assert!(install(&mut db, &d).is_err());
    assert_eq!(
        db.query_row("SELECT count(*) FROM translation", [], |r| r
            .get::<_, usize>(0))
            .unwrap(),
        1
    );
}
#[test]
#[ignore]
fn real_dictionary() {
    let tmp = tempfile::tempdir().unwrap();
    let v = json!({"database":tmp.path().join("test.db")});
    let result = update(&v).unwrap();
    assert!(result["count"].as_u64().unwrap() > 1000);
    assert!(!matches(&v, "language:").is_empty());
}

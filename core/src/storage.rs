use rusqlite::{Connection, Result};
use std::path::Path;

const V1: &str = "
CREATE TABLE gallery(
 id INTEGER PRIMARY KEY, owner TEXT NOT NULL, site TEXT NOT NULL CHECK(site IN ('eh','ex')),
 gid INTEGER NOT NULL CHECK(gid>0), token TEXT NOT NULL, title TEXT NOT NULL,
 UNIQUE(owner,site,gid));
CREATE TABLE history(
 gallery_id INTEGER PRIMARY KEY REFERENCES gallery(id), page INTEGER NOT NULL CHECK(page>=0),
 viewed_at INTEGER NOT NULL);
PRAGMA user_version=1;";

const V2: &str = "
CREATE TABLE bookmark(
 gallery_id INTEGER REFERENCES gallery(id) NOT NULL, page INTEGER NOT NULL CHECK(page>=0),
 PRIMARY KEY(gallery_id,page));
CREATE TABLE favorite(gallery_id INTEGER PRIMARY KEY REFERENCES gallery(id));
CREATE TABLE search(
 owner TEXT NOT NULL, site TEXT NOT NULL, query TEXT NOT NULL, used_at INTEGER NOT NULL,
 PRIMARY KEY(owner,site,query));
CREATE TABLE download(
 gallery_id INTEGER PRIMARY KEY REFERENCES gallery(id), state TEXT NOT NULL, directory TEXT NOT NULL);
PRAGMA user_version=2;";

pub fn open(path: &Path) -> Result<Connection> {
    let mut db = Connection::open(path)?;
    db.execute_batch("PRAGMA foreign_keys=ON;")?;
    let tx = db.transaction()?;
    match tx.query_row("PRAGMA user_version", [], |row| row.get::<_, i32>(0))? {
        0 => tx.execute_batch(V1)?,
        1..=7 => (),
        _ => return Err(rusqlite::Error::InvalidQuery),
    }
    if tx.query_row("PRAGMA user_version", [], |row| row.get::<_, i32>(0))? == 1 {
        tx.execute_batch(V2)?;
    }
    if tx.query_row("PRAGMA user_version", [], |r| r.get::<_, i32>(0))? == 2 {
        tx.execute_batch(
            "ALTER TABLE download ADD COLUMN total INTEGER DEFAULT 0;
          ALTER TABLE download ADD COLUMN done INTEGER DEFAULT 0;
          ALTER TABLE download ADD COLUMN detail TEXT DEFAULT '{}';
          ALTER TABLE download ADD COLUMN label TEXT DEFAULT '';
          ALTER TABLE download ADD COLUMN position INTEGER DEFAULT 0;
          PRAGMA user_version=3;",
        )?;
    }
    if tx.query_row("PRAGMA user_version", [], |r| r.get::<_, i32>(0))? == 3 {
        tx.execute_batch("ALTER TABLE gallery ADD COLUMN cover TEXT; PRAGMA user_version=4;")?;
    }
    if tx.query_row("PRAGMA user_version", [], |r| r.get::<_, i32>(0))? == 4 {
        tx.execute_batch(
            "ALTER TABLE history ADD COLUMN fraction REAL NOT NULL DEFAULT 0;
            CREATE TABLE translation(tag TEXT PRIMARY KEY, name TEXT NOT NULL);
            PRAGMA user_version=5;",
        )?;
    }
    if tx.query_row("PRAGMA user_version", [], |r| r.get::<_, i32>(0))? == 5 {
        tx.execute_batch("ALTER TABLE download ADD COLUMN tree TEXT NOT NULL DEFAULT '';
            CREATE TABLE document_page(gallery_id INTEGER NOT NULL REFERENCES download(gallery_id) ON DELETE CASCADE,
            page INTEGER NOT NULL,uri TEXT NOT NULL,digest TEXT NOT NULL,PRIMARY KEY(gallery_id,page));
            PRAGMA user_version=6;")?;
    }
    if tx.query_row("PRAGMA user_version", [], |r| r.get::<_, i32>(0))? == 6 {
        tx.execute_batch("CREATE TABLE damaged_page(
            gallery_id INTEGER NOT NULL REFERENCES download(gallery_id) ON DELETE CASCADE,
            page INTEGER NOT NULL, PRIMARY KEY(gallery_id,page));
            PRAGMA user_version=7;")?;
    }
    tx.commit()?;
    Ok(db)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn upgrade_rolls_back_and_can_resume() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("old.db");
        let db = Connection::open(&path).unwrap();
        db.execute_batch(V1).unwrap();
        db.execute_batch(
            "INSERT INTO gallery VALUES(1,'guest','eh',7,'token','title');
            INSERT INTO history VALUES(1,8,123); CREATE TABLE favorite(dummy INTEGER);",
        )
        .unwrap();
        assert!(open(&path).is_err());
        assert!(db.prepare("SELECT * FROM bookmark").is_err());
        db.execute_batch("DROP TABLE favorite").unwrap();
        let upgraded = open(&path).unwrap();
        assert_eq!(
            upgraded
                .query_row("SELECT page FROM history", [], |r| r.get::<_, i32>(0))
                .unwrap(),
            8
        );
        assert!(upgraded.prepare("SELECT * FROM download").is_ok());
    }
}

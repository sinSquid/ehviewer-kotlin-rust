use super::*;
use std::{
    collections::BTreeSet,
    fs,
    hash::{DefaultHasher, Hash, Hasher},
    path::{Path, PathBuf},
    time::SystemTime,
};

// One index per app database. Old extensionless reading files remain usable.
struct Index {
    files: HashMap<PathBuf, (SystemTime, u64)>,
    oldest: BTreeSet<(SystemTime, PathBuf)>,
    bytes: u64,
    limit: u64,
    leases: HashMap<String, PathBuf>,
}

static INDEX: LazyLock<Mutex<HashMap<PathBuf, Index>>> = LazyLock::new(Default::default);

pub(super) fn root(v: &V) -> R<PathBuf> {
    Path::new(string(v, "database"))
        .parent()
        .map(|p| p.join("reading"))
        .ok_or("storage")
}

impl Index {
    fn scan(root: &Path) -> Self {
        let mut index = Self {
            files: HashMap::new(),
            oldest: BTreeSet::new(),
            bytes: 0,
            limit: 512 << 20,
            leases: HashMap::new(),
        };
        for dir in fs::read_dir(root).into_iter().flatten().flatten() {
            for entry in fs::read_dir(dir.path()).into_iter().flatten().flatten() {
                if is_stage(&entry.path()) {
                    let _ = fs::remove_file(entry.path());
                } else if entry.path().extension().is_none() {
                    if let Ok(meta) = entry.metadata() {
                        index.record(
                            &entry.path(),
                            meta.modified().unwrap_or(SystemTime::UNIX_EPOCH),
                            meta.len(),
                        );
                    }
                }
            }
        }
        index
    }

    fn record(&mut self, path: &Path, now: SystemTime, bytes: u64) {
        if let Some((time, old)) = self.files.insert(path.to_owned(), (now, bytes)) {
            self.oldest.remove(&(time, path.to_owned()));
            self.bytes -= old;
        }
        self.oldest.insert((now, path.to_owned()));
        self.bytes += bytes;
    }

    fn trim(&mut self, limit: u64) {
        if self.bytes <= limit {
            return;
        }
        let mut keep = Vec::new();
        while self.bytes > limit {
            let Some((time, path)) = self.oldest.pop_first() else {
                break;
            };
            if self.leases.values().any(|p| *p == path)
                || pages::visible_file(&path)
                || (fs::remove_file(&path).is_err() && path.exists())
            {
                keep.push((time, path));
            } else if let Some((_, len)) = self.files.remove(&path) {
                self.bytes -= len;
            }
        }
        self.oldest.extend(keep);
    }
}

pub(super) fn protect(v: &V, path: &Path) -> R<()> {
    let dir = root(v)?;
    let mut indexes = INDEX.lock().unwrap();
    let index = indexes
        .entry(dir.clone())
        .or_insert_with(|| Index::scan(&dir));
    if let Some(&(_, len)) = index.files.get(path) {
        index.record(path, SystemTime::now(), len);
    }
    if let Some(id) = v["lease"].as_str().filter(|id| !id.is_empty()) {
        index.leases.insert(id.to_owned(), path.to_owned());
    }
    Ok(())
}

pub(super) fn manage(v: &V, release: bool) -> R<V> {
    let dir = root(v)?;
    let mut indexes = INDEX.lock().unwrap();
    if release && !indexes.contains_key(&dir) {
        return Ok(json!({}));
    }
    let index = indexes
        .entry(dir.clone())
        .or_insert_with(|| Index::scan(&dir));
    if release {
        if let Some(path) = index.leases.remove(string(v, "lease")) {
            if is_stage(&path) { let _ = fs::remove_file(path); }
        }
        index.trim(index.limit);
    } else {
        let cap = string(v, "cap").parse::<u64>().unwrap_or(512).min(8192) << 20;
        if cap != 0 {
            index.limit = cap;
        }
        index.trim(cap);
    }
    Ok(json!({"mb":index.bytes >> 20}))
}

// Only the owner of a per-path flight writes the temporary file.
pub(super) fn store(v: &V, path: &Path, input: impl Read, max: u64) -> R<V> {
    let root = root(v)?;
    fs::create_dir_all(path.parent().ok_or("storage")?).map_err(|_| "storage")?;
    let tmp = path.with_extension("part");
    let result = (|| {
        let mut file = fs::File::create(&tmp).map_err(|_| "storage")?;
        let started = std::time::Instant::now();
        let len = std::io::copy(&mut input.take(max + 1), &mut file).map_err(|e| {
            if e.kind() == std::io::ErrorKind::StorageFull {
                "storage"
            } else {
                "transfer"
            }
        })?;
        let transfer_ms = started.elapsed().as_millis();
        if len < 32 || len > max {
            return Err("parse");
        }
        drop(file);
        publish(&root, path, &tmp, len, transfer_ms)
    })();
    if result.is_err() {
        let _ = fs::remove_file(tmp);
    }
    result
}

fn is_stage(path: &Path) -> bool {
    path.extension().and_then(|s|s.to_str()).is_some_and(|s|s.starts_with("refresh-"))
}

// A lease owns the private replacement until Android confirms successful pixel decoding.
pub(super) fn promote(v: &V) -> R<V> {
    let mut indexes = INDEX.lock().unwrap();
    let index = indexes.get_mut(&root(v)?).ok_or("storage")?;
    let lease = string(v,"lease");
    let stage = index.leases.get(lease).filter(|p|is_stage(p)).ok_or("storage")?;
    let path = stage.with_extension("");
    let len = fs::metadata(stage).map_err(|_|"storage")?.len();
    fs::rename(stage,&path).map_err(|_|"storage")?;
    index.leases.insert(lease.to_owned(),path.clone());
    index.record(&path,SystemTime::now(),len);
    index.trim(index.limit);
    Ok(json!({"path":path}))
}

pub(super) fn publish(root: &Path, path: &Path, tmp: &Path, len: u64, transfer_ms: u128) -> R<V> {
    let mut page = pages::cached_page(tmp)?;
    let mut indexes = INDEX.lock().unwrap();
    let index = indexes
        .entry(root.to_owned())
        .or_insert_with(|| Index::scan(root));
    fs::rename(tmp, path).map_err(|_| "storage")?;
    if is_stage(path) {
        page["staged"] = json!(true);
    } else {
        index.record(path, SystemTime::now(), len);
        index.trim(index.limit);
    }
    page["path"] = json!(path);
    page["cacheHit"] = json!(false);
    page["transferMs"] = json!(transfer_ms);
    Ok(page)
}

fn cover_path(v: &V, base: &str, cookie: &str, url: &str) -> R<PathBuf> {
    let mut key = DefaultHasher::new();
    (base, cookie, url).hash(&mut key);
    Ok(root(v)?.join("covers").join(format!("{:x}", key.finish())))
}

pub(super) fn cover(v: &V, base: &str, cookie: &str, url: Url) -> R<V> {
    let path = cover_path(v, base, cookie, url.as_str())?;
    protect(v, &path)?;
    shared(format!("cover:{}", path.display()), || {
        if v["retry"] != "yes" && path.is_file() {
            if let Ok(hit) = pages::cached_page(&path) {
                return Ok(hit);
            }
        }
        let mut req = client().get(url.clone()).header("Referer", base);
        if url.as_str().starts_with(base) {
            req = req.header("Cookie", cookie);
        }
        let response = checked(req.send())?;
        if !response
            .headers()
            .get("content-type")
            .is_some_and(|h| h.as_bytes().starts_with(b"image/"))
        {
            return Err("parse");
        }
        store(v, &path, response, 8 << 20)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn refresh_requires_decode_confirmation() {
        let dir=tempfile::tempdir().unwrap();
        let v=json!({"database":dir.path().join("db"),"lease":"123"});
        let old=root(&v).unwrap().join("book/1");
        fs::create_dir_all(old.parent().unwrap()).unwrap();
        fs::write(&old,b"old").unwrap();
        let stage=old.with_extension("refresh-123");
        protect(&v,&stage).unwrap();
        fs::write(&stage,b"invalid").unwrap();
        manage(&v,true).unwrap();
        assert_eq!(fs::read(&old).unwrap(),b"old");
        assert!(!stage.exists());
        protect(&v,&stage).unwrap();
        fs::write(&stage,b"new").unwrap();
        promote(&v).unwrap();
        manage(&v,true).unwrap();
        assert_eq!(fs::read(old).unwrap(),b"new");
    }

    #[test]
    fn warm_start_reopens_all_covers_without_fetching() {
        let dir = tempfile::tempdir().unwrap();
        let v = json!({"database":dir.path().join("db"), "site":"eh"});
        let root = root(&v).unwrap();
        fs::create_dir_all(root.join("covers")).unwrap();
        let urls: Vec<_> = (0..120)
            .map(|i| format!("https://ehgt.org/fixture-{i}.png"))
            .collect();
        for url in &urls {
            let path = cover_path(&v, EH, "", url).unwrap();
            image::RgbImage::new(10, 10)
                .save_with_format(path, image::ImageFormat::Png)
                .unwrap();
        }
        for url in &urls {
            let mut call = v.clone();
            call["url"] = json!(url);
            let hit = read(&call, "image").unwrap();
            assert_eq!(hit["cacheHit"], true);
            assert!(hit["bytes"].is_null());
        }
        assert_eq!(INDEX.lock().unwrap()[&root].files.len(), 120);
    }

    #[test]
    fn cover_hit_is_local_isolated_and_protected() {
        let dir = tempfile::tempdir().unwrap();
        let url = "https://ehgt.org/sample.jpg";
        let v = json!({"database":dir.path().join("db"),"lease":"a","cap":"0"});
        let path = cover_path(&v, EH, "", url).unwrap();
        assert_ne!(path, cover_path(&v, EX, "", url).unwrap());
        assert_ne!(path, cover_path(&v, EH, "account", url).unwrap());
        let mut png = std::io::Cursor::new(Vec::new());
        image::RgbImage::new(17, 39)
            .write_to(&mut png, image::ImageFormat::Png)
            .unwrap();
        let data = png.into_inner();
        protect(&v, &path).unwrap();
        store(&v, &path, data.as_slice(), 1024).unwrap();
        assert!(store(&v, &path, data.as_slice(), 32).is_err());
        assert_eq!(
            cover(&v, EH, "", Url::parse(url).unwrap()).unwrap()["cacheHit"],
            true
        );
        manage(&v, false).unwrap();
        assert!(path.is_file());
        manage(&v, true).unwrap();
        manage(&v, false).unwrap();
        assert!(!path.exists());
    }
}

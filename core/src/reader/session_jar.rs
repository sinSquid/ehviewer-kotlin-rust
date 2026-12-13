use cookie_store::{Cookie, CookieStore as Store};
use reqwest::{Url, cookie::CookieStore, header::HeaderValue};
use serde_json::Value;
use std::{cell::RefCell, collections::BTreeMap, sync::Mutex};

pub type Archive = BTreeMap<String, Value>;
thread_local! {
    static BASE: RefCell<Option<Archive>> = const { RefCell::new(None) };
    static CHANGES: RefCell<Archive> = RefCell::new(Archive::new());
}

pub fn take_base() -> Option<Archive> {
    BASE.with(|slot| slot.borrow_mut().take())
}

pub fn take_changes() -> Archive {
    CHANGES.with(|slot| std::mem::take(&mut *slot.borrow_mut()))
}

pub struct SessionJar {
    store: Mutex<Store>,
    // An authenticated client sends an immutable snapshot. Concurrent responses
    // publish their own deltas at the JNI boundary.
    origin: Option<Url>,
}

impl SessionJar {
    pub fn new(origin: Option<Url>, archive: Option<&Archive>) -> Result<Self, super::ReaderError> {
        let store = Store::from_cookies(
            archive
                .into_iter()
                .flat_map(|items| items.values())
                .map(|v| serde_json::from_value::<Cookie<'static>>(v.clone())),
            false,
        )
        .map_err(|_| super::ReaderError::Authentication)?;
        Ok(Self {
            store: Mutex::new(store),
            origin,
        })
    }

    pub fn add_cookie_str(&self, field: &str, url: &Url) {
        let _ = self.store.lock().unwrap().parse(field, url);
    }

    pub fn has_login_token(&self, url: &Url, token: &str) -> bool {
        self.store.lock().unwrap().get_request_values(url)
            .any(|(name, value)| name == "AVS" && value == token)
    }

    /// Clean the isolated login or restored snapshot. Keep unrelated cookies
    /// and any matching server-issued AVS, including its original expiry and scope.
    pub fn discard_other_login_tokens(&self, origin: &Url, keep: Option<&str>) {
        let mut store = self.store.lock().unwrap();
        let obsolete: Vec<_> = store.iter_unexpired()
            .filter(|c| c.domain.matches(origin) && c.name() == "AVS" && Some(c.value()) != keep)
            .map(|c| (String::from(&c.domain), String::from(&c.path)))
            .collect();
        for (domain, path) in obsolete {
            store.remove(&domain, &path, "AVS");
        }
    }

    pub fn archive(&self, url: &Url) -> Archive {
        self.store
            .lock()
            .unwrap()
            .iter_unexpired()
            .filter(|c| c.domain.matches(url))
            .map(|c| (Self::key(c), serde_json::to_value(c).unwrap()))
            .collect()
    }

    fn key(c: &Cookie<'_>) -> String {
        format!(
            "{}\n{}\n{}",
            String::from(&c.domain),
            String::from(&c.path),
            c.name()
        )
    }

    pub fn request_header(&self, url: &Url) -> Option<HeaderValue> {
        if self.origin.as_ref()?.origin() != url.origin() {
            return None;
        }
        CHANGES.with(|pending| {
            let pending = pending.borrow();
            if pending.is_empty() {
                return self.cookies(url);
            }
            let mut archive = self.archive(url);
            for (key, value) in pending.iter() {
                if value.is_null() {
                    archive.remove(key);
                } else {
                    archive.insert(key.clone(), value.clone());
                }
            }
            Self::new(self.origin.clone(), Some(&archive))
                .ok()?
                .cookies(url)
        })
    }

    pub fn capture(&self, response: &reqwest::blocking::Response) {
        if !self
            .origin
            .as_ref()
            .is_some_and(|o| o.origin() == response.url().origin())
        {
            return;
        }
        for h in response.headers().get_all(reqwest::header::SET_COOKIE) {
            let Some(c) = h
                .to_str()
                .ok()
                .and_then(|v| Cookie::parse(v, response.url()).ok())
            else {
                continue;
            };
            if !c.domain.matches(response.url()) {
                continue;
            }
            BASE.with(|slot| {
                slot.borrow_mut()
                    .get_or_insert_with(|| self.archive(response.url()));
            });
            let value = if c.is_expired() {
                Value::Null
            } else {
                serde_json::to_value(&c).unwrap()
            };
            CHANGES.with(|slot| slot.borrow_mut().insert(Self::key(&c), value));
        }
    }
}

impl CookieStore for SessionJar {
    fn cookies(&self, url: &Url) -> Option<HeaderValue> {
        if self
            .origin
            .as_ref()
            .is_some_and(|o| o.origin() != url.origin())
        {
            return None;
        }
        let store = self.store.lock().unwrap();
        let value = store
            .get_request_values(url)
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ");
        if value.is_empty() {
            None
        } else {
            HeaderValue::from_str(&value).ok()
        }
    }

    fn set_cookies(&self, headers: &mut dyn Iterator<Item = &HeaderValue>, url: &Url) {
        if self.origin.is_none() {
            for h in headers {
                if let Ok(s) = h.to_str() {
                    self.add_cookie_str(s, url)
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn restored_cookies_keep_expiration_paths_and_origin() {
        let origin = Url::parse("https://api.example.test/").unwrap();
        let jar = SessionJar::new(None, None).unwrap();
        jar.add_cookie_str("AVS=test; Secure; Path=/; Max-Age=3600", &origin);
        jar.add_cookie_str("other=test; Path=/folder", &origin);
        let archive = jar.archive(&origin);
        let restored = SessionJar::new(Some(origin.clone()), Some(&archive)).unwrap();
        assert_eq!(restored.cookies(&origin).unwrap(), "AVS=test");
        assert!(
            restored
                .cookies(&origin.join("folder/1").unwrap())
                .unwrap()
                .to_str()
                .unwrap()
                .contains("other=test")
        );
        assert!(
            restored
                .cookies(&Url::parse("https://images.example.test/").unwrap())
                .is_none()
        );
        jar.add_cookie_str("AVS=; Path=/; Max-Age=0", &origin);
        assert!(
            SessionJar::new(Some(origin.clone()), Some(&jar.archive(&origin)))
                .unwrap()
                .cookies(&origin)
                .is_none()
        );
    }
}

use aes::Aes256;
use aes::cipher::{BlockDecrypt, KeyInit};
use base64::{Engine, engine::general_purpose::STANDARD};
use image::{DynamicImage, ImageFormat, ImageReader, RgbImage};
use reqwest::blocking::{Client, RequestBuilder, Response};
use reqwest::cookie::CookieStore;
pub(crate) mod session_jar;
use session_jar::{Archive, SessionJar};
use reqwest::redirect::Policy;
use reqwest::{Proxy, Url};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::fs::{self, File};
use std::io::{self, Read, Seek};
#[cfg(test)]
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
mod resources;
use resources::ImageBudget;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tempfile::NamedTempFile;
use thiserror::Error;

const APP_VERSION: &str = "2.1.15";
const API_RESPONSE_LIMIT: u64 = 2 * 1024 * 1024;
const IMAGE_RESPONSE_LIMIT: u64 = 32 * 1024 * 1024;
const MAX_IMAGE_EDGE: u32 = 32_768;
const MAX_IMAGE_PIXELS: u64 = 32 * 1024 * 1024;

mod routes;
pub use routes::{DEFAULT_API, DEFAULT_IMAGES, RouteKind};

#[cfg(target_os = "android")]
pub(crate) mod api_timing {
    use std::cell::Cell;
    use std::time::{Duration, Instant};

    // The JNI dispatch and reqwest blocking calls run on the same caller thread.
    thread_local! { static HTTP_TIME: Cell<Option<Duration>> = const { Cell::new(None) }; }

    thread_local! { static DEADLINE: Cell<Option<Instant>> = const { Cell::new(None) }; }

    pub(super) fn limit(request: &mut reqwest::blocking::Request) -> Result<(), super::ReaderError> {
        if let Some(end) = DEADLINE.get() {
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() { return Err(super::ReaderError::ResponseTimeout); }
            *request.timeout_mut() = Some(left);
        }
        Ok(())
    }

    pub(crate) struct RequestTiming(Instant);

    impl RequestTiming {
        pub(crate) fn start(budget: Option<u64>) -> Self {
            DEADLINE.set(budget.map(|ms| Instant::now() + Duration::from_millis(ms.min(6000))));
            HTTP_TIME.set(Some(Duration::ZERO));
            Self(Instant::now())
        }

        pub(crate) fn elapsed(&self) -> (Duration, Duration) {
            (self.0.elapsed(), HTTP_TIME.get().unwrap_or_default())
        }
    }

    impl Drop for RequestTiming {
        fn drop(&mut self) {
            HTTP_TIME.set(None);
            DEADLINE.set(None);
        }
    }

    pub(super) fn measure_http<T>(action: impl FnOnce() -> T) -> T {
        let started = HTTP_TIME.get().map(|_| Instant::now());
        let result = action();
        if let Some(started) = started {
            HTTP_TIME.set(HTTP_TIME.get().map(|total| total + started.elapsed()));
        }
        result
    }
}

#[cfg(target_os = "android")]
use api_timing::measure_http;

#[cfg(not(target_os = "android"))]
fn measure_http<T>(action: impl FnOnce() -> T) -> T {
    action()
}

#[derive(Debug, Error)]
pub enum ReaderError {
    #[error("{0}")]
    ChapterData(Box<ReaderError>),
    #[error("invalid server URL or proxy configuration")]
    Configuration,
    #[error("device clock cannot be used for the request")]
    Clock,
    #[error("network request failed")]
    Network(#[from] reqwest::Error),
    #[error("server returned HTTP status {0}")]
    Http(u16),
    #[error("server returned HTTP status 429")]
    RateLimited(Option<String>),
    #[error("network request timed out")]
    ResponseTimeout,
    #[error("network response could not be read")]
    ResponseBody(#[source] io::Error),
    #[error("service returned status {0}")]
    Service(u64),
    #[error("invalid service response")]
    Response,
    #[error("response exceeds the size limit")]
    ResponseTooLarge,
    #[error("chapter page order is missing or invalid")]
    Chapter,
    #[error("invalid catalog filter")]
    CatalogFilter,
    #[error("account authentication failed")]
    Authentication,
    #[error("website_verification_required")]
    WebsiteVerification,
    #[error("page is outside the chapter")]
    PageIndex,
    #[error("image cannot be decoded within the supported dimensions")]
    Image,
    #[error("unable to read or save a page file")]
    File(#[from] io::Error),
}

#[derive(Debug, Serialize, Deserialize)]
pub struct Chapter {
    pub album_id: u64,
    pub chapter_id: u64,
    pub title: String,
    pages: Vec<String>,
    scramble_id: u64,
}

#[derive(Deserialize)]
pub struct PageTarget {
    album_id: u64,
    chapter_id: u64,
    scramble_id: u64,
    name: String,
}


#[derive(Debug, Serialize)]
pub struct Album {
    pub id: u64,
    pub title: String,
    pub chapters: Vec<ChapterSummary>,
    pub favorite: Option<bool>,
    pub authors: Vec<String>,
    pub description: Option<String>,
    pub tags: Vec<String>,
    pub works: Vec<String>,
    pub actors: Vec<String>,
    pub liked: Option<bool>,
    pub total_views: Option<Value>,
    pub likes: Option<Value>,
    pub total_photos: Option<Value>,
    pub comment_total: Option<Value>,
    pub updated: Option<Value>,
    pub related: Vec<CatalogItem>,
}

#[derive(Debug, Serialize)]
pub struct ChapterSummary {
    pub id: u64,
    pub title: String,
}

#[derive(Debug, Serialize)]
pub struct CatalogPage {
    pub items: Vec<CatalogItem>,
    pub total: Option<u64>,
    pub folders: Vec<FavoriteFolder>,
}

#[derive(Debug, Serialize)]
pub struct FavoriteFolder {
    id: u64,
    name: String,
}

#[derive(Deserialize)]
#[serde(tag = "operation", rename_all = "snake_case")]
pub enum FolderMutation {
    Add { name: String },
    Rename { folder: u64, name: String },
    Delete { folder: u64 },
    Move { folder: u64, album: u64 },
}

#[derive(Serialize, Deserialize, PartialEq)]
pub struct AccountSession {
    pub uid: u64,
    pub username: String,
    pub origin: String,
    pub cookies: String,
    #[serde(default)]
    pub cookie_jar: Option<Archive>,
}

#[derive(Serialize, Deserialize)]
pub struct DiscussionSession {
    origin: String,
    cookies: String,
}

#[derive(Debug, Serialize)]
pub struct CatalogItem {
    pub id: u64,
    pub title: String,
    pub author: String,
    pub updated: Option<Value>,
    pub published: Option<Value>,
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum CatalogFilter {
    Browse { category: String, period: String },
    Search { query: String, field: u8 },
    Favorites { folder: u64 },
    Weekly { category: String, topic: String },
}

impl Chapter {
    pub fn pages(&self) -> &[String] {
        &self.pages
    }
}

#[derive(Debug, Serialize)]
pub struct PageFile {
    pub path: PathBuf,
    pub width: u32,
    pub height: u32,
}

pub struct ReaderClient {
    http: Client,
    api_origin: Url,
    image_origin: Url,
    session_ready: Mutex<bool>,
    jar: Arc<SessionJar>,
    authenticated: bool,
    account_id: Option<u64>,
}

impl ReaderClient {
    pub fn new(
        api_origin: &str,
        image_origin: &str,
        proxy: Option<&str>,
    ) -> Result<Self, ReaderError> {
        Self::with_session(api_origin, image_origin, proxy, None)
    }

    pub fn with_session(
        api_origin: &str,
        image_origin: &str,
        proxy: Option<&str>,
        session: Option<&AccountSession>,
    ) -> Result<Self, ReaderError> {
        let api_origin = origin(api_origin)?;
        let bound = session.filter(|s| s.uid > 0 && s.origin == api_origin.as_str());
        let jar = Arc::new(SessionJar::new(session.map(|_| api_origin.clone()), bound.and_then(|s| s.cookie_jar.as_ref()))?);
        if let Some(session) = bound {
            if session.cookie_jar.is_none() {
                for field in session.cookies.split(';').map(str::trim) {
                    jar.add_cookie_str(field, &api_origin);
                }
            } else if let Some(token) = session.cookies.split(';').rev()
                .find_map(|field| field.trim().strip_prefix("AVS="))
                .filter(|token| !token.is_empty())
            {
                // Older login records kept the authoritative response token last in this header.
                // Only prune duplicates if that token still exists, unexpired, in the jar.
                if jar.has_login_token(&api_origin, token) {
                    jar.discard_other_login_tokens(&api_origin, Some(token));
                }
            }
        }
        let authenticated = bound.is_some() && jar.cookies(&api_origin).is_some_and(|h|
            h.to_str().unwrap_or("").split(';').any(|c| c.trim().strip_prefix("AVS=").is_some_and(|v| !v.is_empty())));
        let bound_origin = session.map(|_| api_origin.origin());
        let mut builder = Client::builder()
            .no_proxy()
            .redirect(Policy::custom(move |attempt| {
                if attempt.previous().first().is_some_and(|url| Some(url.origin()) == bound_origin) {
                    return attempt.stop();
                }
                if attempt.previous().len() >= 5 {
                    attempt.error("too many redirects")
                } else if attempt.previous().first().is_some_and(|source| source.origin() == attempt.url().origin()) {
                    attempt.follow()
                } else {
                    attempt.stop()
                }
            }))
            .connect_timeout(Duration::from_secs(3))
            .timeout(Duration::from_secs(15))
            .user_agent(concat!(
                "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) ",
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36",
            ));
        if session.is_none() { builder = builder.cookie_provider(Arc::clone(&jar)); }
        if let Some(proxy) = proxy {
            builder = builder.proxy(Proxy::all(proxy).map_err(|_| ReaderError::Configuration)?);
        }
        Ok(Self {
            http: if authenticated {
                resources::authenticated_transport(api_origin.as_str(), proxy, || builder.build())?
            } else { builder.build()? },
            api_origin,
            image_origin: origin(image_origin)?,
            session_ready: Mutex::new(authenticated),
            jar,
            authenticated,
            account_id: session.filter(|_| authenticated).map(|item| item.uid),
        })
    }

    pub fn weekly_options(&self) -> Result<Value, ReaderError> {
        self.read_api("week", &[])
    }

    pub fn catalog_directory(&self) -> Result<Value, ReaderError> {
        self.read_api("categories", &[])
    }

    pub fn comments(&self, album: u64, page: u32) -> Result<Value, ReaderError> {
        if album == 0 || page == 0 {
            return Err(ReaderError::CatalogFilter);
        }
        self.read_api(
            "forum",
            &[
                ("mode", "all"),
                ("aid", &album.to_string()),
                ("page", &page.to_string()),
            ],
        )
    }

    pub fn discussion_login(
        &self,
        website: &str,
        username: &str,
        password: &str,
    ) -> Result<DiscussionSession, ReaderError> {
        let site = origin(website)?;
        if username.trim().is_empty()
            || password.is_empty()
            || username.len() > 320
            || password.len() > 1024
        {
            return Err(ReaderError::Authentication);
        }
        let response = self
            .http
            .post(site.join("login").map_err(|_| ReaderError::Configuration)?)
            .header("Referer", site.as_str())
            .header("X-Requested-With", "XMLHttpRequest")
            .form(&[
                ("username", username.trim()),
                ("password", password),
                ("id_remember", "on"),
                ("login_remember", "on"),
                ("submit_login", ""),
            ])
            .send()?;
        let web_jar = SessionJar::new(None, None)?;
        web_jar.set_cookies(&mut response.headers().get_all(reqwest::header::SET_COOKIE).iter(), response.url());
        let value: Value = serde_json::from_slice(&read_discussion_body(response)?)
            .map_err(|_| ReaderError::Authentication)?;
        if value.get("status").and_then(Value::as_i64) != Some(1) {
            return Err(ReaderError::Authentication);
        }
        let cookies = web_jar.cookies(&site).or_else(|| (!self.authenticated).then(|| self.jar.cookies(&site)).flatten())
            .and_then(|header| header.to_str().ok().map(str::to_owned))
            .filter(|header| {
                header
                    .split(';')
                    .any(|cookie| cookie.trim().starts_with("AVS="))
            })
            .ok_or(ReaderError::Authentication)?;
        Ok(DiscussionSession {
            origin: site.to_string(),
            cookies,
        })
    }

    pub fn publish_comment(
        &self,
        website: &str,
        session: &DiscussionSession,
        album: u64,
        text: &str,
        reply: Option<u64>,
        author: &str,
    ) -> Result<(), ReaderError> {
        let site = origin(website)?;
        let text = text.trim();
        if album == 0
            || text.is_empty()
            || text.chars().count() > 3000
            || author.len() > 320
            || session.origin != site.as_str()
        {
            return Err(ReaderError::Authentication);
        }
        let album = album.to_string();
        let reply_id = reply.map(|value| value.to_string());
        let mut form = vec![
            ("video_id", album.as_str()),
            ("comment", text),
            ("originator", author),
        ];
        if let Some(id) = reply_id.as_deref() {
            form.extend([
                ("comment_id", id),
                ("is_reply", "1"),
                ("forum_subject", "1"),
            ]);
        } else {
            form.push(("status", "true"));
        }
        let reference = site
            .join(&format!("album/{album}"))
            .map_err(|_| ReaderError::Configuration)?;
        let response = self
            .http
            .post(
                site.join("ajax/album_comment")
                    .map_err(|_| ReaderError::Configuration)?,
            )
            .header("Referer", reference.as_str())
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Cookie", &session.cookies)
            .form(&form)
            .send()?;
        let value: Value = serde_json::from_slice(&read_discussion_body(response)?)
            .map_err(|_| ReaderError::Response)?;
        if value.get("err").and_then(Value::as_bool) != Some(false) {
            return Err(ReaderError::Response);
        }
        Ok(())
    }

    pub fn daily_check_in_status(&self, day: u8) -> Result<bool, ReaderError> {
        let account = self.account_id.ok_or(ReaderError::Authentication)?;
        let options = self.read_api("daily", &[("user_id", &account.to_string())])?;
        signed_on_day(&options, day).ok_or(ReaderError::Response)
    }

    pub fn check_in(&self, day: u8) -> Result<String, ReaderError> {
        let account = self
            .account_id
            .ok_or(ReaderError::Authentication)?
            .to_string();
        let options = self.read_api("daily", &[("user_id", &account)])?;
        if signed_on_day(&options, day) == Some(true) {
            return Ok("今日已签到".into());
        }
        let task = options.get("daily_id").ok_or(ReaderError::Response)?;
        let task = task
            .as_str()
            .map(str::to_owned)
            .or_else(|| task.as_u64().map(|id| id.to_string()))
            .filter(|id| !id.is_empty() && id.len() <= 128)
            .ok_or(ReaderError::Response)?;
        let (response, time) = self.api_request(
            "daily_chk",
            &[],
            false,
            Some(&[("user_id", &account), ("daily_id", &task)]),
        )?;
        let value = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)?;
        let message = value
            .get("msg")
            .and_then(Value::as_str)
            .ok_or(ReaderError::Response)?;
        if ["Jcoin:", "EXP:", "签到成功", "簽到成功", "已经签到", "已經簽到", "今日已签到", "今日已簽到"]
            .iter()
            .any(|keyword| message.contains(keyword))
        {
            Ok(message.to_owned())
        } else {
            Err(ReaderError::Response)
        }
    }

    fn read_api(&self, endpoint: &str, query: &[(&str, &str)]) -> Result<Value, ReaderError> {
        self.ensure_session()?;
        let (response, time) = self.api_get(endpoint, query, false)?;
        api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)
    }

    pub fn login(&self, username: &str, password: &str) -> Result<AccountSession, ReaderError> {
        if username.trim().is_empty()
            || password.is_empty()
            || username.len() > 320
            || password.len() > 1024
        {
            return Err(ReaderError::Authentication);
        }
        self.ensure_session()?;
        self.jar.discard_other_login_tokens(&self.api_origin, None);
        let (response, time) = self.api_request(
            "login",
            &[],
            false,
            Some(&[("username", username.trim()), ("password", password)]),
        )?;
        let value = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)?;
        let result: ApiLogin =
            serde_json::from_value(value).map_err(|_| ReaderError::Authentication)?;
        let uid = result
            .uid
            .value()
            .filter(|id| *id > 0)
            .ok_or(ReaderError::Authentication)?;
        if result.token.is_empty()
            || result.token.len() > 4096
            || !result
                .token
                .bytes()
                .all(|byte| byte.is_ascii_graphic() && !matches!(byte, b';' | b',' | b'"' | b'\\'))
        {
            return Err(ReaderError::Authentication);
        }
        self.jar.discard_other_login_tokens(&self.api_origin, Some(&result.token));
        let token = format!("AVS={}", result.token);
        if !self.jar.has_login_token(&self.api_origin, &result.token) {
            self.jar.add_cookie_str(&token, &self.api_origin);
        }
        let cookies = self.jar.cookies(&self.api_origin)
            .and_then(|header| header.to_str().ok().map(str::to_owned))
            .ok_or(ReaderError::Authentication)?;
        Ok(AccountSession {
            cookie_jar: Some(self.jar.archive(&self.api_origin)),
            uid,
            username: result.username,
            origin: self.api_origin.to_string(),
            cookies,
        })
    }

    pub fn validate_session(&self) -> Result<(), ReaderError> {
        if !self.authenticated {
            return Err(ReaderError::Authentication);
        }
        self.read_api("favorite", &[("page", "1"), ("folder_id", "0"), ("o", "mr")])?;
        let current = self.jar.request_header(&self.api_origin);
        if !current.as_ref().and_then(|h| h.to_str().ok()).is_some_and(|cookies|
            cookies.split(';').any(|c| c.trim().strip_prefix("AVS=").is_some_and(|v| !v.is_empty()))) {
            return Err(ReaderError::Authentication);
        }
        Ok(())
    }

    pub fn toggle_favorite(&self, album_id: u64) -> Result<bool, ReaderError> {
        if !self.authenticated || album_id == 0 {
            return Err(ReaderError::Authentication);
        }
        let id = album_id.to_string();
        let (response, time) = self.api_request("favorite", &[], false, Some(&[("aid", &id)]))?;
        let value = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)?;
        if value.get("status").and_then(Value::as_str) != Some("ok") {
            return Err(ReaderError::Response);
        }
        match value.get("type").and_then(Value::as_str) {
            Some("add") => Ok(true),
            Some("remove") => Ok(false),
            _ => Err(ReaderError::Response),
        }
    }

    pub fn manage_folder(&self, mutation: FolderMutation) -> Result<(), ReaderError> {
        if !self.authenticated {
            return Err(ReaderError::Authentication);
        }
        let (action, folder, name, album) = match mutation {
            FolderMutation::Add { name } => ("add", 0, Some(name), None),
            FolderMutation::Rename { folder, name } if folder != 0 => {
                ("edit", folder, Some(name), None)
            }
            FolderMutation::Delete { folder } if folder != 0 => ("del", folder, None, None),
            FolderMutation::Move { folder, album } if album != 0 => {
                ("move", folder, None, Some(album))
            }
            _ => return Err(ReaderError::CatalogFilter),
        };
        let folder_id = folder.to_string();
        let album_id = album.map(|id| id.to_string());
        let mut fields = vec![("type", action), ("folder_id", folder_id.as_str())];
        if let Some(name) = name.as_deref() {
            let name = name.trim();
            if name.is_empty() || name.chars().count() > 120 {
                return Err(ReaderError::CatalogFilter);
            }
            fields.push(("folder_name", name));
        }
        if let Some(id) = album_id.as_deref() {
            fields.push(("aid", id));
        }
        let (response, time) = self.api_request("favorite_folder", &[], false, Some(&fields))?;
        let value = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)?;
        if value
            .get("status")
            .and_then(Value::as_str)
            .is_some_and(|status| status.eq_ignore_ascii_case("ok"))
        {
            Ok(())
        } else {
            Err(ReaderError::Response)
        }
    }

    pub fn catalog(
        &self,
        filter: CatalogFilter,
        page: u32,
        order: &str,
    ) -> Result<CatalogPage, ReaderError> {
        let favorites = matches!(&filter, CatalogFilter::Favorites { .. });
        if page == 0 || !matches!(order, "" | "mr" | "mv" | "mp" | "tr" | "md" | "tf") {
            return Err(ReaderError::CatalogFilter);
        }
        let page_string = page.to_string();
        let (endpoint, query) = match filter {
            CatalogFilter::Weekly { category, topic } => {
                if category.len() > 64 || topic.len() > 64 {
                    return Err(ReaderError::CatalogFilter);
                }
                (
                    "week/filter",
                    vec![("id", category), ("type", topic), ("page", page_string)],
                )
            }
            CatalogFilter::Favorites { folder } => {
                if !self.authenticated {
                    return Err(ReaderError::Authentication);
                }
                (
                    "favorite",
                    vec![
                        ("page", page_string),
                        ("folder_id", folder.to_string()),
                        ("o", order.into()),
                    ],
                )
            }
            CatalogFilter::Browse { category, period } => {
                if !matches!(period.as_str(), "a" | "t" | "w" | "m")
                    || category.len() > 1024
                    || category.chars().any(char::is_control)
                {
                    return Err(ReaderError::CatalogFilter);
                }
                let order = if period == "a" {
                    order.to_owned()
                } else {
                    format!("mv_{period}")
                };
                (
                    "categories/filter",
                    vec![
                        ("page", page_string),
                        ("order", String::new()),
                        ("c", category),
                        ("o", order),
                    ],
                )
            }
            CatalogFilter::Search { query, field } => {
                if query.trim().is_empty() || query.chars().count() > 200 || field > 4 {
                    return Err(ReaderError::CatalogFilter);
                }
                (
                    "search",
                    vec![
                        ("page", page_string),
                        ("search_query", query),
                        ("main_tag", field.to_string()),
                        ("o", order.into()),
                        ("t", "a".into()),
                    ],
                )
            }
        };
        self.ensure_session()?;
        let parameters: Vec<_> = query
            .iter()
            .map(|(key, value)| (*key, value.as_str()))
            .collect();
        let (response, time) = self.api_get(endpoint, &parameters, false)?;
        let payload = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)?;
        if favorites {
            return parse_favorites(payload);
        }
        let result: ApiCatalog =
            serde_json::from_value(payload).map_err(|_| ReaderError::Response)?;
        if let Some(redirect) = result.redirect_aid {
            let id = redirect
                .value()
                .filter(|id| *id > 0)
                .ok_or(ReaderError::Response)?;
            let items = if page == 1 {
                let album = self.album(id)?;
                vec![CatalogItem {
                    id,
                    title: album.title,
                    author: String::new(),
                    updated: album.updated,
                    published: None,
                }]
            } else {
                Vec::new()
            };
            return Ok(CatalogPage {
                items,
                total: Some(1),
                folders: Vec::new(),
            });
        }
        result.into_page()
    }

    pub fn album(&self, album_id: u64) -> Result<Album, ReaderError> {
        if album_id == 0 {
            return Err(ReaderError::Chapter);
        }
        self.ensure_session()?;
        let id = album_id.to_string();
        let (response, time) = self.api_get("album", &[("id", &id)], false)?;
        let payload = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &time)?;
        let album: ApiAlbum = serde_json::from_value(payload).map_err(|_| ReaderError::Chapter)?;
        if album.id.value() != Some(album_id) {
            return Err(ReaderError::Chapter);
        }
        let mut chapters = album
            .series
            .into_iter()
            .map(|item| {
                let id = item
                    .id
                    .value()
                    .filter(|id| *id != 0)
                    .ok_or(ReaderError::Chapter)?;
                Ok(ChapterSummary {
                    id,
                    title: item.name,
                })
            })
            .collect::<Result<Vec<_>, ReaderError>>()?;
        if chapters.is_empty() {
            chapters.push(ChapterSummary {
                id: album_id,
                title: album.name.clone(),
            });
        }
        Ok(Album {
            id: album_id,
            title: album.name,
            chapters,
            favorite: album.is_favorite,
            authors: album.author.unwrap_or_default(),
            description: album.description,
            tags: album.tags.unwrap_or_default(),
            works: album.works.unwrap_or_default(),
            actors: album.actors.unwrap_or_default(),
            liked: album.liked,
            total_views: album.total_views,
            likes: album.likes,
            total_photos: album.total_photos,
            comment_total: album.comment_total,
            updated: album.update_at,
            related: album.related_list.unwrap_or_default().into_iter().filter_map(|v| {
                let id = v.get("id").and_then(|n| n.as_u64().or_else(|| n.as_str()?.parse().ok()))?;
                let title = v.get("name")?.as_str()?.to_owned();
                (id > 0 && id != album_id).then(|| CatalogItem { id, title,
                    author: v.get("author").and_then(Value::as_str).unwrap_or("").into(),
                    published: v.get("adddate").cloned(), updated: v.get("update_at").cloned() })
            }).collect(),
        })
    }

    pub fn cover(&self, album: u64, directory: &Path, retry_after: Option<&str>) -> Result<PathBuf, ReaderError> {
        if album == 0 {
            return Err(ReaderError::Chapter);
        }
        self.artwork("albums", &format!("{album}_3x4.jpg"), directory, retry_after)
    }

    pub fn avatar(&self, name: &str, directory: &Path, retry_after: Option<&str>) -> Result<PathBuf, ReaderError> {
        if !valid_image_name(name) {
            return Err(ReaderError::Image);
        }
        self.artwork("users", name, directory, retry_after)
    }

    fn artwork(&self, kind: &str, name: &str, directory: &Path, retry_after: Option<&str>) -> Result<PathBuf, ReaderError> {
        let root = directory.join(kind);
        let path = root.join(name);
        let file_lock = resources::cache_file(&path);
        let _file_guard = file_lock.lock().unwrap_or_else(|e| e.into_inner());
        if path.is_file() {
            return Ok(path);
        }
        check_image_network(retry_after)?;
        let url = self
            .image_origin
            .join(&format!("media/{kind}/{name}"))
            .map_err(|_| ReaderError::Configuration)?;
        let response = self.send_bound(self.http.get(url).header("Referer", self.api_origin.as_str()))?;
        fs::create_dir_all(&root)?;
        let mut temporary = NamedTempFile::new_in(root)?;
        copy_image_body(response, 4 * 1024 * 1024, temporary.as_file_mut())?;
        temporary.as_file_mut().rewind()?;
        decode_image(io::BufReader::new(temporary.as_file_mut()))?;
        temporary.persist(&path).map_err(|error| error.error)?;
        Ok(path)
    }

    pub fn chapter(&self, album_id: u64, chapter_id: u64) -> Result<Chapter, ReaderError> {
        if album_id == 0 || chapter_id == 0 {
            return Err(ReaderError::Chapter);
        }
        self.ensure_session()?;
        let id = chapter_id.to_string();
        let (mut chapter, timestamp) = self.chapter_data(album_id, chapter_id, &id)
            .map_err(|error| ReaderError::ChapterData(Box::new(error)))?;
        let (response, _) = self.api_get(
            "chapter_view_template",
            &[
                ("id", &id),
                ("mode", "vertical"),
                ("page", "0"),
                ("app_img_shunt", "1"),
                ("express", "off"),
                ("v", &timestamp),
            ],
            true,
        )?;
        let body = read_body(response, API_RESPONSE_LIMIT)?;
        chapter.scramble_id = std::str::from_utf8(&body)
            .ok()
            .and_then(|html| html.split_once("var scramble_id"))
            .and_then(|(_, value)| value.trim_start().strip_prefix('='))
            .and_then(|value| value.split(';').next())
            .and_then(|value| value.trim().parse().ok())
            .ok_or(ReaderError::Response)?;
        Ok(chapter)
    }

    fn chapter_data(&self, album_id: u64, chapter_id: u64, id: &str) -> Result<(Chapter, String), ReaderError> {
        let (response, timestamp) = self.api_get("chapter", &[("id", id)], false)?;
        let payload = api_data(&read_body(response, API_RESPONSE_LIMIT)?, &timestamp)?;
        Ok((parse_chapter(payload, album_id, chapter_id)?, timestamp))
    }

    fn ensure_session(&self) -> Result<(), ReaderError> {
        let mut ready = self
            .session_ready
            .lock()
            .map_err(|_| ReaderError::Response)?;
        if !*ready {
            let (response, timestamp) = self.api_get("setting", &[], false)?;
            api_data(&read_body(response, API_RESPONSE_LIMIT)?, &timestamp)?;
            *ready = true;
        }
        Ok(())
    }

    pub fn page_file(&self, chapter: &Chapter, index: usize, cache: &Path) -> Result<PageFile, ReaderError> {
        let name = chapter.pages.get(index).ok_or(ReaderError::PageIndex)?;
        self.page_target_file(
            &PageTarget {
                album_id: chapter.album_id, chapter_id: chapter.chapter_id,
                scramble_id: chapter.scramble_id, name: name.clone(),
            }, cache, None,
        )
    }

    pub fn page_target_file(&self, page: &PageTarget, cache: &Path, retry_after: Option<&str>) -> Result<PageFile, ReaderError> {
        let name = &page.name;
        if page.album_id == 0 || page.chapter_id == 0 || !valid_image_name(name) {
            return Err(ReaderError::Chapter);
        }
        let chapter_id = page.chapter_id.to_string();
        let directory = cache.join(page.album_id.to_string()).join(&chapter_id);
        let path = directory.join(format!("{}-{name}.png", page.scramble_id));
        let file_lock = resources::cache_file(&path);
        let _file_guard = file_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Ok(file) = File::open(&path)
            && let Ok((width, height)) = checked_dimensions(ImageReader::with_format(
                io::BufReader::new(file),
                ImageFormat::Png,
            ))
        {
            return Ok(PageFile {
                path,
                width,
                height,
            });
        }

        check_image_network(retry_after)?;
        let mut url = self.image_origin.clone();
        url.path_segments_mut()
            .map_err(|_| ReaderError::Configuration)?
            .extend(["media", "photos", &chapter_id, name]);
        let response = self.send_bound(self.http.get(url)
            .header("Accept", "image/*")
            .header("Referer", self.api_origin.as_str())
            .header("X-Requested-With", "com.JMComic3.app"))?;
        fs::create_dir_all(cache)?;
        let mut body = tempfile::tempfile_in(cache)?;
        copy_image_body(response, IMAGE_RESPONSE_LIMIT, &mut body)?;
        body.rewind()?;
        let stem = name.rsplit_once('.').ok_or(ReaderError::Chapter)?.0;
        let strips = strip_count(page.scramble_id, page.chapter_id, stem);
        let (image, _budget) = restore_sampled_image(io::BufReader::new(body), strips)?;

        fs::create_dir_all(&directory)?;
        let mut temporary = NamedTempFile::new_in(&directory)?;
        image
            .write_to(temporary.as_file_mut(), ImageFormat::Png)
            .map_err(|_| ReaderError::Image)?;
        temporary.as_file().sync_all()?;
        temporary.persist(&path).map_err(|error| error.error)?;
        Ok(PageFile {
            path,
            width: image.width(),
            height: image.height(),
        })
    }

    fn api_get(
        &self,
        endpoint: &str,
        query: &[(&str, &str)],
        content: bool,
    ) -> Result<(Response, String), ReaderError> {
        self.api_request(endpoint, query, content, None)
    }

    fn api_request(
        &self,
        endpoint: &str,
        query: &[(&str, &str)],
        content: bool,
        form: Option<&[(&str, &str)]>,
    ) -> Result<(Response, String), ReaderError> {
        let url = self
            .api_origin
            .join(endpoint)
            .map_err(|_| ReaderError::Configuration)?;
        let (request, timestamp) = self.signed_request(url, content, form)?;
        let request = request.query(query);
        let response = measure_http(|| self.send_bound(request))?;
        Ok((response, timestamp))
    }

    fn send_bound(&self, builder: RequestBuilder) -> Result<Response, ReaderError> {
        let mut request = builder.build()?;
        #[cfg(target_os = "android")]
        api_timing::limit(&mut request)?;
        if !self.authenticated || request.url().origin() != self.api_origin.origin() {
            return Ok(self.http.execute(request)?);
        }
        // Handle same-origin redirects here so intermediate Set-Cookie headers count, too.
        for _ in 0..=5 {
            if let Some(header) = self.jar.request_header(request.url()) {
                request.headers_mut().insert(reqwest::header::COOKIE, header);
            } else {
                request.headers_mut().remove(reqwest::header::COOKIE);
            }
            #[cfg(target_os = "android")]
            api_timing::limit(&mut request)?;
            let response = self.http.execute(request.try_clone().ok_or(ReaderError::Configuration)?)?;
            self.jar.capture(&response);
            let code = response.status().as_u16();
            if !matches!(code, 301 | 302 | 303 | 307 | 308) { return Ok(response) }
            let Some(next) = response.headers().get(reqwest::header::LOCATION)
                .and_then(|v| v.to_str().ok()).and_then(|v| response.url().join(v).ok())
                .filter(|u| u.origin() == self.api_origin.origin() && u.username().is_empty() && u.password().is_none())
            else { return Ok(response) };
            if matches!(code, 301..=303) && request.method() == reqwest::Method::POST {
                *request.method_mut() = reqwest::Method::GET;
                *request.body_mut() = None;
                request.headers_mut().remove(reqwest::header::CONTENT_TYPE);
                request.headers_mut().remove(reqwest::header::CONTENT_LENGTH);
            }
            *request.url_mut() = next;
        }
        Err(ReaderError::Response)
    }

    fn signed_request(
        &self,
        url: Url,
        content: bool,
        form: Option<&[(&str, &str)]>,
    ) -> Result<(RequestBuilder, String), ReaderError> {
        let timestamp = timestamp()?;
        let secret = if content {
            "18comicAPPContent"
        } else {
            "18comicAPP"
        };
        let token = format!("{:x}", md5::compute(format!("{timestamp}{secret}")));
        let request = match form {
            Some(form) => self.http.post(url).form(form),
            None => self.http.get(url),
        };
        let request = request
            .header("token", token)
            .header("tokenparam", format!("{timestamp},{APP_VERSION}"));
        Ok((request, timestamp))
    }
}

fn origin(input: &str) -> Result<Url, ReaderError> {
    let mut url = Url::parse(input).map_err(|_| ReaderError::Configuration)?;
    if !matches!(url.scheme(), "https" | "http")
        || url.host().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
        || url.path() != "/"
    {
        return Err(ReaderError::Configuration);
    }
    url.set_path("/");
    Ok(url)
}

fn signed_on_day(options: &Value, day: u8) -> Option<bool> {
    if !(1..=31).contains(&day) {
        return None;
    }
    let weeks = options.get("record")?.as_array()?;
    let entry = weeks.iter().filter_map(Value::as_array).flatten().find(|entry| {
        let date = entry.get("date");
        date.and_then(Value::as_u64)
            .or_else(|| date?.as_str()?.parse().ok()) == Some(u64::from(day))
    })?;
    match entry.get("signed")? {
        Value::Null => Some(false),
        value => value.as_bool(),
    }
}

fn timestamp() -> Result<String, ReaderError> {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|time| time.as_secs().to_string())
        .map_err(|_| ReaderError::Clock)
}

fn read_discussion_body(response: Response) -> Result<Vec<u8>, ReaderError> {
    if response.status() == reqwest::StatusCode::FORBIDDEN
        && response
            .headers()
            .get("cf-mitigated")
            .is_some_and(|value| value.as_bytes().eq_ignore_ascii_case(b"challenge"))
    {
        return Err(ReaderError::WebsiteVerification);
    }
    read_body(response, API_RESPONSE_LIMIT)
}

fn check_image_network(retry_after: Option<&str>) -> Result<(), ReaderError> {
    if let Some(seconds) = retry_after {
        return Err(ReaderError::RateLimited(Some(seconds.to_owned())));
    }
    Ok(())
}

fn read_body(response: Response, limit: u64) -> Result<Vec<u8>, ReaderError> {
    let mut bytes = Vec::new();
    copy_body(response, limit, &mut bytes)?;
    Ok(bytes)
}

fn copy_image_body(response: Response, limit: u64, output: &mut impl io::Write) -> Result<(), ReaderError> {
    // Compressed images spill to disk. Release the transfer reservation before reserving decode memory.
    let _transfer = ImageBudget::acquire(256 * 1024);
    copy_body(response, limit, output)
}

fn copy_body(response: Response, limit: u64, output: &mut impl io::Write) -> Result<(), ReaderError> {
    if response.status() == reqwest::StatusCode::TOO_MANY_REQUESTS {
        let retry_after = response
            .headers()
            .get(reqwest::header::RETRY_AFTER)
            .and_then(|value| value.to_str().ok())
            .filter(|value| value.len() <= 128)
            .map(str::to_owned);
        return Err(ReaderError::RateLimited(retry_after));
    }
    if !response.status().is_success() {
        return Err(ReaderError::Http(response.status().as_u16()));
    }
    if response
        .content_length()
        .is_some_and(|length| length > limit)
    {
        return Err(ReaderError::ResponseTooLarge);
    }
    let bytes = measure_http(|| io::copy(&mut response.take(limit + 1), output))
        .map_err(|error| {
            let timed_out = error.kind() == io::ErrorKind::TimedOut
                || error.get_ref()
                    .and_then(|source| source.downcast_ref::<reqwest::Error>())
                    .is_some_and(reqwest::Error::is_timeout);
            if timed_out {
                ReaderError::ResponseTimeout
            } else {
                ReaderError::ResponseBody(error)
            }
        })?;
    if bytes > limit {
        return Err(ReaderError::ResponseTooLarge);
    }
    Ok(())
}

#[derive(Deserialize)]
#[serde(untagged)]
enum Number {
    Numeric(u64),
    Text(String),
}

impl Number {
    fn value(&self) -> Option<u64> {
        match self {
            Self::Numeric(value) => Some(*value),
            Self::Text(value) => value.parse().ok(),
        }
    }
}

#[derive(Deserialize)]
struct ApiEnvelope {
    code: Number,
    data: Option<Value>,
}

fn api_data(bytes: &[u8], timestamp: &str) -> Result<Value, ReaderError> {
    let response: ApiEnvelope = serde_json::from_slice(bytes).map_err(|_| ReaderError::Response)?;
    let code = response.code.value().ok_or(ReaderError::Response)?;
    if code != 200 {
        return Err(ReaderError::Service(code));
    }
    let data = response.data.ok_or(ReaderError::Response)?;
    let encoded = data.as_str().ok_or(ReaderError::Response)?;
    decode_encrypted_json(encoded, &format!("{timestamp}185Hcomic3PAPP7R"))
}

fn decode_encrypted_json(encoded: &str, key_material: &str) -> Result<Value, ReaderError> {
    let mut payload = STANDARD
        .decode(encoded)
        .map_err(|_| ReaderError::Response)?;
    if payload.is_empty() || !payload.len().is_multiple_of(16) {
        return Err(ReaderError::Response);
    }
    let key = format!("{:x}", md5::compute(key_material));
    let cipher = Aes256::new_from_slice(key.as_bytes()).map_err(|_| ReaderError::Response)?;
    for block in payload.as_chunks_mut::<16>().0 {
        cipher.decrypt_block(block.into());
    }
    let padding = payload[payload.len() - 1] as usize;
    if !(1..=16).contains(&padding)
        || !payload[payload.len() - padding..]
            .iter()
            .all(|byte| *byte as usize == padding)
    {
        return Err(ReaderError::Response);
    }
    serde_json::from_slice(&payload[..payload.len() - padding]).map_err(|_| ReaderError::Response)
}

#[derive(Deserialize)]
struct ApiChapter {
    id: Number,
    series_id: Number,
    name: String,
    images: Vec<String>,
}

#[derive(Deserialize)]
struct ApiAlbum {
    id: Number,
    name: String,
    #[serde(default)]
    series: Vec<ApiSeries>,
    is_favorite: Option<bool>,
    author: Option<Vec<String>>,
    description: Option<String>,
    tags: Option<Vec<String>>,
    works: Option<Vec<String>>,
    actors: Option<Vec<String>>,
    liked: Option<bool>,
    total_views: Option<Value>,
    likes: Option<Value>,
    total_photos: Option<Value>,
    comment_total: Option<Value>,
    update_at: Option<Value>,
    #[serde(default)]
    related_list: Option<Vec<Value>>,
}

#[derive(Deserialize)]
struct ApiLogin {
    uid: Number,
    username: String,
    #[serde(rename = "s")]
    token: String,
}

#[derive(Deserialize)]
struct ApiCatalog {
    #[serde(default, alias = "list")]
    content: Vec<ApiCatalogItem>,
    total: Option<Number>,
    redirect_aid: Option<Number>,
    folder_list: Option<Vec<ApiFavoriteFolder>>,
}

#[derive(Deserialize)]
struct ApiFavoriteFolder {
    #[serde(rename = "FID")]
    id: Number,
    name: String,
}

impl ApiCatalog {
    fn into_page(self) -> Result<CatalogPage, ReaderError> {
        let total = self
            .total
            .map(|count| count.value().ok_or(ReaderError::Response))
            .transpose()?;
        let items = self
            .content
            .into_iter()
            .map(|item| {
                let id = item
                    .id
                    .value()
                    .filter(|id| *id > 0)
                    .ok_or(ReaderError::Response)?;
                Ok(CatalogItem {
                    id,
                    title: item.name,
                    author: item.author.unwrap_or_default(),
                    updated: item.update_at,
                    published: item.adddate,
                })
            })
            .collect::<Result<_, ReaderError>>()?;
        let folders = self
            .folder_list
            .unwrap_or_default()
            .into_iter()
            .map(|folder| {
                Ok(FavoriteFolder {
                    id: folder.id.value().ok_or(ReaderError::Response)?,
                    name: folder.name,
                })
            })
            .collect::<Result<_, ReaderError>>()?;
        Ok(CatalogPage {
            items,
            total,
            folders,
        })
    }
}

#[derive(Deserialize)]
struct ApiCatalogItem {
    id: Number,
    name: String,
    author: Option<String>,
    update_at: Option<Value>,
    adddate: Option<Value>,
}

fn parse_favorites(payload: Value) -> Result<CatalogPage, ReaderError> {
    fn collection(value: Option<&Value>) -> Result<Vec<&Value>, ReaderError> {
        match value {
            None | Some(Value::Null) => Ok(Vec::new()),
            Some(Value::Array(items)) => Ok(items.iter().collect()),
            Some(Value::Object(items)) if items.keys().all(|key| key.parse::<u64>().is_ok()) => {
                let mut ordered: Vec<_> = items.iter().collect();
                ordered.sort_by_key(|(key, _)| key.parse::<u64>().unwrap_or_default());
                Ok(ordered.into_iter().map(|(_, item)| item).collect())
            }
            _ => Err(ReaderError::Response),
        }
    }
    fn number(value: &Value) -> Option<u64> {
        value.as_u64().or_else(|| value.as_str()?.parse().ok())
    }

    let list = payload
        .get("list")
        .or_else(|| payload.get("content"))
        .ok_or(ReaderError::Response)?;
    let rows = collection(Some(list))?;
    let items: Vec<_> = rows.iter().filter_map(|item| {
        let id = number(item.get("id")?).filter(|id| *id > 0)?;
        let title = item.get("name")?.as_str()?.to_owned();
        let author = match item.get("author") {
            Some(Value::String(name)) => name.clone(),
            Some(Value::Array(names)) => names.iter().filter_map(Value::as_str).collect::<Vec<_>>().join("、"),
            _ => String::new(),
        };
        Some(CatalogItem { id, title, author, published: item.get("adddate").cloned(), updated: item.get("update_at").cloned() })
    }).collect();
    if !rows.is_empty() && items.is_empty() {
        return Err(ReaderError::Response);
    }
    let folders = collection(payload.get("folder_list"))?.into_iter().filter_map(|folder| {
        let id = number(folder.get("FID").or_else(|| folder.get("0"))?)?;
        let name = folder.get("name").or_else(|| folder.get("2"))?.as_str()?.to_owned();
        Some(FavoriteFolder { id, name })
    }).collect();
    Ok(CatalogPage {
        items,
        total: payload.get("total").and_then(number),
        folders,
    })
}

#[derive(Deserialize)]
struct ApiSeries {
    id: Number,
    name: String,
}

fn parse_chapter(payload: Value, album_id: u64, chapter_id: u64) -> Result<Chapter, ReaderError> {
    let chapter: ApiChapter = serde_json::from_value(payload).map_err(|_| ReaderError::Chapter)?;
    let series_id = chapter.series_id.value().ok_or(ReaderError::Chapter)?;
    let reported_album = if series_id == 0 {
        chapter_id
    } else {
        series_id
    };
    if chapter.id.value() != Some(chapter_id)
        || album_id != reported_album
        || chapter.images.is_empty()
        || chapter.images.len() > 4096
        || chapter.images.iter().any(|name| !valid_image_name(name))
    {
        return Err(ReaderError::Chapter);
    }
    Ok(Chapter {
        album_id,
        chapter_id,
        title: chapter.name,
        pages: chapter.images,
        scramble_id: 0,
    })
}

fn valid_image_name(name: &str) -> bool {
    let Some((stem, extension)) = name.rsplit_once('.') else {
        return false;
    };
    !stem.is_empty()
        && name.len() <= 128
        && stem
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_'))
        && matches!(
            extension.to_ascii_lowercase().as_str(),
            "jpg" | "jpeg" | "png" | "webp" | "gif"
        )
}

fn strip_count(scramble_id: u64, chapter_id: u64, stem: &str) -> u32 {
    if chapter_id < scramble_id {
        return 0;
    }
    if chapter_id < 268_850 {
        return 10;
    }
    let range = if chapter_id < 421_926 { 10 } else { 8 };
    let digest = md5::compute(format!("{chapter_id}{stem}"));
    let last = b"0123456789abcdef"[(digest.0[15] & 15) as usize] as u32;
    (last % range) * 2 + 2
}

fn checked_dimensions(
    reader: ImageReader<impl io::BufRead + io::Seek>,
) -> Result<(u32, u32), ReaderError> {
    let (width, height) = reader.into_dimensions().map_err(|_| ReaderError::Image)?;
    if width == 0
        || height == 0
        || width > MAX_IMAGE_EDGE
        || height > MAX_IMAGE_EDGE
        || u64::from(width) * u64::from(height) > MAX_IMAGE_PIXELS
    {
        return Err(ReaderError::Image);
    }
    Ok((width, height))
}

fn decode_image(mut source: impl io::BufRead + io::Seek) -> Result<(DynamicImage, ImageBudget), ReaderError> {
    let reader = ImageReader::new(&mut source).with_guessed_format()?;
    let format = reader.format().ok_or(ReaderError::Image)?;
    let (width, height) = checked_dimensions(reader)?;
    source.rewind()?;
    let budget = ImageBudget::acquire(u64::from(width) * u64::from(height) * 12);
    let image = ImageReader::with_format(source, format).decode().map_err(|_| ReaderError::Image)?;
    Ok((image, budget))
}

#[cfg(test)]
fn restore_image(bytes: &[u8], strips: u32) -> Result<DynamicImage, ReaderError> {
    restore_sampled_image(Cursor::new(bytes), strips).map(|(image, _)| image)
}

fn restore_sampled_image(source: impl io::BufRead + io::Seek, strips: u32) -> Result<(DynamicImage, ImageBudget), ReaderError> {
    let (image, budget) = decode_image(source)?;
    let (width, height) = (image.width(), image.height());
    if strips == 0 {
        return Ok((image, budget));
    }
    if strips > height {
        return Err(ReaderError::Image);
    }

    let mut pixels = image.into_rgb8().into_raw();
    let stride = width as usize * 3;
    let strip_height = height / strips;
    let remainder = height % strips;
    // Reorder rows by following the permutation cycles. One row of scratch space
    // replaces a second decoded image, including when the first strip is taller.
    let destination = |row: usize| {
        let row = row as u32;
        if row >= height - strip_height - remainder {
            (row - (height - strip_height - remainder)) as usize
        } else {
            let strip = (height - remainder - 1 - row) / strip_height;
            let start = height - strip_height * (strip + 1) - remainder;
            (strip_height * strip + remainder + row - start) as usize
        }
    };
    let mut visited = vec![false; height as usize];
    let mut scratch = vec![0; stride];
    for start in 0..height as usize {
        if visited[start] {
            continue;
        }
        scratch.copy_from_slice(&pixels[start * stride..(start + 1) * stride]);
        let mut row = start;
        loop {
            visited[row] = true;
            row = destination(row);
            scratch.swap_with_slice(&mut pixels[row * stride..(row + 1) * stride]);
            if row == start {
                break;
            }
        }
    }
    Ok((DynamicImage::ImageRgb8(
        RgbImage::from_raw(width, height, pixels).ok_or(ReaderError::Image)?,
    ), budget))
}

#[cfg(test)]
mod tests {
    use super::*;
    use aes::cipher::BlockEncrypt;
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;
    use std::thread;

    const CHAPTER: &str =
        r#"{"id":"438516","series_id":0,"name":"fixture","images":["00001.webp","00002.webp"]}"#;

    #[test]
    fn catalog_handles_both_identifier_formats_and_nullable_totals() {
        let response: ApiCatalog = serde_json::from_value(serde_json::json!({
            "total": "90",
            "content": [
                {"id": "11", "name": "first", "author": "reference", "adddate":"2019-12-25", "update_at":1797001554},
                {"id": 12, "name": "second", "author": null}
            ]
        }))
        .unwrap();
        let page = response.into_page().unwrap();
        assert_eq!(page.total, Some(90));
        assert_eq!(
            page.items.iter().map(|item| item.id).collect::<Vec<_>>(),
            [11, 12]
        );
        assert_eq!(page.items[1].author, "");
        assert_eq!(page.items[0].published.as_ref().unwrap(), "2019-12-25");
        assert_eq!(page.items[0].updated.as_ref().unwrap(), 1797001554);
        assert!(page.items[1].published.is_none());
        let empty: ApiCatalog =
            serde_json::from_value(serde_json::json!({"total": null, "content": []})).unwrap();
        assert!(empty.into_page().unwrap().items.is_empty());
    }

    #[test]
    fn stored_session_is_only_restored_on_its_original_api_origin() {
        let session = AccountSession {
            cookie_jar: None,
            uid: 1,
            username: "fixture".to_owned(),
            origin: "https://api.example.invalid/".to_owned(),
            cookies: "AVS=fixture-only; CF=synthetic".to_owned(),
        };
        let original = ReaderClient::with_session(
            &session.origin,
            "https://images.example.invalid/",
            None,
            Some(&session),
        )
        .unwrap();
        assert!(original.authenticated);
        assert!(original.jar.cookies(&original.api_origin).is_some());
        assert!(original.jar.cookies(&original.image_origin).is_none());
        let other = ReaderClient::with_session(
            "https://different.example.invalid/",
            "https://images.example.invalid/",
            None,
            Some(&session),
        )
        .unwrap();
        assert!(!other.authenticated);
        assert!(other.jar.cookies(&other.api_origin).is_none());
    }

    #[test]
    fn folder_actions_use_the_authenticated_endpoint_and_expected_form() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin = format!("http://{}/", listener.local_addr().unwrap());
        listener.set_nonblocking(true).unwrap();
        let server = thread::spawn(move || {
            let deadline = std::time::Instant::now() + Duration::from_secs(7);
            for expected in [
                "type=add&folder_id=0&folder_name=New",
                "type=edit&folder_id=7&folder_name=Renamed",
                "type=move&folder_id=7&aid=42",
                "type=del&folder_id=7",
            ] {
                let mut socket = loop {
                    match listener.accept() {
                        Ok((socket, _)) => break socket,
                        Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                            assert!(
                                std::time::Instant::now() < deadline,
                                "missing folder request"
                            );
                            thread::sleep(Duration::from_millis(5));
                        }
                        Err(error) => panic!("fixture: {error}"),
                    }
                };
                socket.set_nonblocking(false).unwrap();
                socket
                    .set_read_timeout(Some(Duration::from_secs(2)))
                    .unwrap();
                let mut reader = BufReader::new(&mut socket);
                let mut head = String::new();
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap() == 0 || line == "\r\n" {
                        break;
                    }
                    head.push_str(&line);
                }
                let headers = head.to_ascii_lowercase();
                assert!(head.starts_with("POST /favorite_folder HTTP/"));
                assert!(headers.contains("cookie: avs=fixture"));
                let time = headers
                    .lines()
                    .find_map(|line| line.strip_prefix("tokenparam: "))
                    .unwrap()
                    .split(',')
                    .next()
                    .unwrap();
                let length: usize = headers
                    .lines()
                    .find_map(|line| line.strip_prefix("content-length: "))
                    .unwrap()
                    .parse()
                    .unwrap();
                let mut body = vec![0; length];
                reader.read_exact(&mut body).unwrap();
                assert_eq!(body, expected.as_bytes());
                let payload = encrypted_envelope(r#"{"status":"ok"}"#, time);
                write!(
                    socket,
                    "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    payload.len()
                )
                .unwrap();
                socket.write_all(&payload).unwrap();
            }
        });
        let session = AccountSession {
            cookie_jar: None,
            uid: 1,
            username: "fixture".into(),
            origin: origin.clone(),
            cookies: "AVS=fixture".into(),
        };
        let client = ReaderClient::with_session(&origin, &origin, None, Some(&session)).unwrap();
        for mutation in [
            FolderMutation::Add { name: "New".into() },
            FolderMutation::Rename {
                folder: 7,
                name: "Renamed".into(),
            },
            FolderMutation::Move {
                folder: 7,
                album: 42,
            },
            FolderMutation::Delete { folder: 7 },
        ] {
            client.manage_folder(mutation).unwrap();
        }
        assert!(
            client
                .manage_folder(FolderMutation::Delete { folder: 0 })
                .is_err()
        );
        server.join().unwrap();
    }

    #[test]
    fn check_in_and_web_comments_send_explicit_payloads() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin = format!("http://{}/", listener.local_addr().unwrap());
        listener.set_nonblocking(true).unwrap();
        let server = thread::spawn(move || {
            let cases = [
                ("GET /daily?user_id=1 ", "", r#"{"daily_id":19}"#, true),
                (
                    "POST /daily_chk ",
                    "user_id=1&daily_id=19",
                    r#"{"msg":"Jcoin:10 EXP:10"}"#,
                    true,
                ),
                (
                    "POST /login ",
                    "username=test&password=fixture&id_remember=on&login_remember=on&submit_login=",
                    r#"{"status":1}"#,
                    false,
                ),
                (
                    "POST /ajax/album_comment ",
                    "video_id=42&comment=fixture&originator=&status=true",
                    r#"{"err":false}"#,
                    false,
                ),
                (
                    "POST /ajax/album_comment ",
                    "video_id=42&comment=reply&originator=test&comment_id=17&is_reply=1&forum_subject=1",
                    r#"{"err":false}"#,
                    false,
                ),
                (
                    "POST /login ",
                    "username=blocked&password=fixture&id_remember=on&login_remember=on&submit_login=",
                    "<html>Browser verification required</html>",
                    false,
                ),
            ];
            let deadline = std::time::Instant::now() + Duration::from_secs(8);
            for (request, expected, data, encrypted) in cases {
                let mut socket = loop {
                    match listener.accept() {
                        Ok((socket, _)) => break socket,
                        Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                            assert!(std::time::Instant::now() < deadline);
                            thread::sleep(Duration::from_millis(5));
                        }
                        Err(error) => panic!("fixture: {error}"),
                    }
                };
                socket.set_nonblocking(false).unwrap();
                socket
                    .set_read_timeout(Some(Duration::from_secs(2)))
                    .unwrap();
                let mut reader = BufReader::new(&mut socket);
                let mut head = String::new();
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap() == 0 || line == "\r\n" {
                        break;
                    }
                    head.push_str(&line);
                }
                assert!(
                    head.starts_with(request),
                    "fixture received the wrong route"
                );
                let headers = head.to_ascii_lowercase();
                let length = headers
                    .lines()
                    .find_map(|line| line.strip_prefix("content-length: "))
                    .and_then(|value| value.parse::<usize>().ok())
                    .unwrap_or(0);
                let mut body = vec![0; length];
                reader.read_exact(&mut body).unwrap();
                assert_eq!(body, expected.as_bytes());
                if request.contains("album_comment") {
                    assert!(headers.contains("cookie: avs=web-fixture"));
                }
                let payload = if encrypted {
                    let time = headers
                        .lines()
                        .find_map(|line| line.strip_prefix("tokenparam: "))
                        .unwrap()
                        .split(',')
                        .next()
                        .unwrap();
                    encrypted_envelope(data, time)
                } else {
                    data.as_bytes().to_vec()
                };
                let blocked = expected.starts_with("username=blocked&");
                let status = if blocked { "403 Forbidden" } else { "200 OK" };
                let cookie = if blocked {
                    "cf-mitigated: challenge\r\n"
                } else if request.contains("/login") {
                    "Set-Cookie: AVS=web-fixture; Path=/\r\n"
                } else {
                    ""
                };
                write!(
                    socket,
                    "HTTP/1.1 {status}\r\nContent-Length: {}\r\n{cookie}Connection: close\r\n\r\n",
                    payload.len()
                )
                .unwrap();
                socket.write_all(&payload).unwrap();
            }
        });
        let session = AccountSession {
            cookie_jar: None,
            uid: 1,
            username: "test".into(),
            origin: origin.clone(),
            cookies: "AVS=app-fixture".into(),
        };
        let client = ReaderClient::with_session(&origin, &origin, None, Some(&session)).unwrap();
        assert_eq!(client.check_in(7).unwrap(), "Jcoin:10 EXP:10");
        let web = client.discussion_login(&origin, "test", "fixture").unwrap();
        client
            .publish_comment(&origin, &web, 42, "fixture", None, "")
            .unwrap();
        client
            .publish_comment(&origin, &web, 42, "reply", Some(17), "test")
            .unwrap();
        assert!(matches!(
            client.discussion_login(&origin, "blocked", "fixture"),
            Err(ReaderError::WebsiteVerification),
        ));
        server.join().unwrap();
    }

    #[test]
    #[ignore = "calls the live weekly and comment listing through an explicitly configured source"]
    fn reads_weekly_filter_and_comments_live() {
        let api = std::env::var("JASMINE_TEST_API_ORIGIN").unwrap();
        let cdn = std::env::var("JASMINE_TEST_IMAGE_ORIGIN").unwrap();
        let album = std::env::var("JASMINE_TEST_ALBUM_ID")
            .unwrap()
            .parse()
            .unwrap();
        let client = ReaderClient::new(&api, &cdn, None).unwrap();
        let week = client.weekly_options().unwrap();
        let dates = week["categories"].as_array().unwrap();
        let topic = week["type"].as_array().unwrap().last().unwrap()["id"]
            .as_str()
            .unwrap();
        let results: Vec<_> = dates
            .iter()
            .take(2)
            .map(|date| {
                client
                    .catalog(
                        CatalogFilter::Weekly {
                            category: date["id"].as_str().unwrap().into(),
                            topic: topic.into(),
                        },
                        1,
                        "mr",
                    )
                    .unwrap()
                    .items
                    .into_iter()
                    .map(|item| item.id)
                    .collect::<Vec<_>>()
            })
            .collect();
        assert_eq!(results.len(), 2);
        assert!(!results[0].is_empty());
        assert_ne!(results[0], results[1]);
        let comments = client.comments(album, 1).unwrap();
        assert!(!comments["list"].as_array().unwrap().is_empty());
    }

    #[test]
    #[ignore = "compares anonymous first pages on a live catalog"]
    fn live_catalog_orders() {
        let api = std::env::var("JASMINE_TEST_API_ORIGIN").unwrap();
        let client = ReaderClient::new(&api, &api, None).unwrap();
        for query in [None, Some("日常"), Some("校园")] {
            let mut seen = std::collections::HashMap::new();
            for order in ["", "mr", "mv", "mp", "tr", "md", "tf"] {
                let filter = if let Some(term) = query {
                    CatalogFilter::Search { query: term.into(), field: 0 }
                } else {
                    CatalogFilter::Browse { category: "0".into(), period: "a".into() }
                };
                let page = client.catalog(filter, 1, order).unwrap();
                let ids: Vec<_> = page.items.iter().map(|item| item.id).collect();
                assert!(!ids.is_empty());
                println!("query={query:?} order={order} same_as={:?}", seen.insert(ids, order));
            }
        }
    }

    #[test]
    #[ignore = "calls the live catalog through an explicitly configured source"]
    fn browses_and_searches_live_catalog() {
        let api = std::env::var("JASMINE_TEST_API_ORIGIN").unwrap();
        let cdn = std::env::var("JASMINE_TEST_IMAGE_ORIGIN").unwrap();
        let id: u64 = std::env::var("JASMINE_TEST_ALBUM_ID")
            .unwrap()
            .parse()
            .unwrap();
        let client = ReaderClient::new(&api, &cdn, None).unwrap();
        for (page, period) in [(1, "a"), (11, "a"), (1, "w")] {
            let results = client
                .catalog(
                    CatalogFilter::Browse {
                        category: "0".into(),
                        period: period.into(),
                    },
                    page,
                    "mr",
                )
                .unwrap();
            assert!(!results.items.is_empty());
            println!(
                "catalog page {page}, period {period}, {} items",
                results.items.len()
            );
        }
        let results = client
            .catalog(
                CatalogFilter::Search {
                    query: id.to_string(),
                    field: 0,
                },
                1,
                "mr",
            )
            .unwrap();
        assert_eq!(results.items.first().map(|item| item.id), Some(id));
    }

    #[test]
    fn decodes_python_reference_and_validates_chapter_identity() {
        // Encrypted using the Python reference protocol and a synthetic payload.
        let response = br#"{"code":200,"data":"lq+FK02CdHyClSmVcFWbySvHvDz25TfT6F173SzuikqqQvPbhK67+2hsi6XkFvkCFkNC50unXZmSkkKsrcGTobLhjAt5y6J9pV6h7gjnKiW2RXqj8xYzdcqy7DOdcgZa"}"#;
        let payload = api_data(response, "1760000000").unwrap();
        assert!(matches!(
            parse_chapter(payload.clone(), 1, 438516),
            Err(ReaderError::Chapter)
        ));
        let chapter = parse_chapter(payload, 438516, 438516).unwrap();
        assert_eq!(chapter.pages(), ["00001.webp", "00002.webp"]);
        assert_eq!(chapter.title, "fixture");
        assert!(matches!(
            api_data(response, "1760000001"),
            Err(ReaderError::Response)
        ));
        assert!(matches!(
            api_data(br#"{"code":403}"#, "1760000000"),
            Err(ReaderError::Service(403))
        ));
    }

    #[test]
    fn validates_multi_chapter_membership_and_page_order() {
        let chapter = serde_json::json!({
            "id": 2, "series_id": "1", "name": "chapter", "images": ["00002.png", "00001.png"],
        });
        assert_eq!(
            parse_chapter(chapter.clone(), 1, 2).unwrap().pages(),
            ["00002.png", "00001.png"]
        );
        for images in [serde_json::json!([]), serde_json::json!(["../escape.png"])] {
            let mut invalid = chapter.clone();
            invalid["images"] = images;
            assert!(matches!(
                parse_chapter(invalid, 1, 2),
                Err(ReaderError::Chapter)
            ));
        }
    }

    #[test]
    fn restores_odd_image_height_like_python_reference() {
        let ids = [220979, 220980, 268850, 421925, 421926, 438516];
        assert_eq!(
            ids.map(|id| strip_count(220980, id, "00001")),
            [0, 10, 6, 18, 14, 6]
        );
        let image = restore_image(&stripe_fixture(), 4).unwrap().into_rgb8();
        let rows: Vec<u8> = (0..image.height())
            .map(|y| image.get_pixel(0, y)[0])
            .collect();
        assert_eq!(rows, [9, 10, 11, 12, 6, 7, 8, 3, 4, 5, 0, 1, 2]);
    }

    #[test]
    fn fetches_validated_pages_and_retries_a_failed_image_without_caching_it() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin = format!("http://{}/", listener.local_addr().unwrap());
        listener.set_nonblocking(true).unwrap();
        let server = thread::spawn(move || {
            let deadline = std::time::Instant::now() + Duration::from_secs(8);
            for index in 0..5 {
                let mut socket = loop {
                    match listener.accept() {
                        Ok((socket, _)) => break socket,
                        Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                            assert!(
                                std::time::Instant::now() < deadline,
                                "missing request {index}"
                            );
                            thread::sleep(Duration::from_millis(5));
                        }
                        Err(error) => panic!("fixture server: {error}"),
                    }
                };
                socket.set_nonblocking(false).unwrap();
                socket
                    .set_read_timeout(Some(Duration::from_secs(2)))
                    .unwrap();
                let mut reader = BufReader::new(&mut socket);
                let mut request = String::new();
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap() == 0 || line == "\r\n" {
                        break;
                    }
                    request.push_str(&line);
                }
                let path = request
                    .lines()
                    .next()
                    .unwrap()
                    .split_ascii_whitespace()
                    .nth(1)
                    .unwrap();
                let headers = request.to_ascii_lowercase();
                let mut cookie = "";
                let payload = match index {
                    0 | 1 => {
                        assert_eq!(
                            path,
                            if index == 0 {
                                "/setting"
                            } else {
                                "/chapter?id=438516"
                            }
                        );
                        if index == 0 {
                            cookie = "Set-Cookie: fixture=valid; Path=/\r\n";
                        } else {
                            assert!(headers.contains("cookie: fixture=valid"));
                        }
                        let time = headers
                            .lines()
                            .find_map(|line| line.strip_prefix("tokenparam: "))
                            .unwrap()
                            .split(',')
                            .next()
                            .unwrap();
                        let data = if index == 0 {
                            r#"{"version":"fixture"}"#
                        } else {
                            CHAPTER
                        };
                        encrypted_envelope(data, time)
                    }
                    2 => {
                        assert!(path.starts_with("/chapter_view_template?id=438516&"));
                        let time = headers
                            .lines()
                            .find_map(|line| line.strip_prefix("tokenparam: "))
                            .unwrap()
                            .split(',')
                            .next()
                            .unwrap();
                        let token =
                            format!("{:x}", md5::compute(format!("{time}18comicAPPContent")));
                        assert!(
                            headers
                                .lines()
                                .any(|line| line == format!("token: {token}"))
                        );
                        b"<script>var scramble_id = 220980;</script>".to_vec()
                    }
                    _ => {
                        assert_eq!(path, "/media/photos/438516/00001.webp");
                        if index == 3 {
                            b"bad image".to_vec()
                        } else {
                            stripe_fixture()
                        }
                    }
                };
                write!(
                    socket,
                    "HTTP/1.1 200 OK\r\nContent-Length: {}\r\n{cookie}Connection: close\r\n\r\n",
                    payload.len()
                )
                .unwrap();
                socket.write_all(&payload).unwrap();
            }
        });
        let client = ReaderClient::new(&origin, &origin, None).unwrap();
        let cache = tempfile::tempdir().unwrap();
        let chapter = client.chapter(438516, 438516).unwrap();
        assert_eq!(chapter.pages().len(), 2);
        assert!(matches!(
            client.page_file(&chapter, 2, cache.path()),
            Err(ReaderError::PageIndex)
        ));
        assert!(matches!(
            client.page_file(&chapter, 0, cache.path()),
            Err(ReaderError::Image)
        ));
        assert_eq!(fs::read_dir(cache.path()).unwrap().count(), 0);
        let page = client.page_file(&chapter, 0, cache.path()).unwrap();
        server.join().unwrap();
        assert_eq!((page.width, page.height), (2, 13));
        assert_eq!(
            client.page_file(&chapter, 0, cache.path()).unwrap().path,
            page.path
        );
    }

    #[test]
    #[ignore = "uses a live service and temporary files; supply approved fixture IDs and origins"]
    fn reads_live_chapter_fixture() {
        let api = std::env::var("JASMINE_TEST_API_ORIGIN").unwrap();
        let cdn = std::env::var("JASMINE_TEST_IMAGE_ORIGIN").unwrap();
        let album = std::env::var("JASMINE_TEST_ALBUM_ID")
            .unwrap()
            .parse()
            .unwrap();
        let chapter_id = std::env::var("JASMINE_TEST_CHAPTER_ID")
            .unwrap()
            .parse()
            .unwrap();
        let proxy = std::env::var("JASMINE_TEST_PROXY").ok();
        let client = ReaderClient::new(&api, &cdn, proxy.as_deref()).unwrap();
        let cache = tempfile::tempdir().unwrap();
        let chapter = client
            .chapter(album, chapter_id)
            .unwrap_or_else(|error| panic!("chapter: {error}"));
        let page = client
            .page_file(&chapter, 0, cache.path())
            .unwrap_or_else(|error| panic!("page: {error}"));
        assert!(page.path.is_file());
        let pixels = image::open(&page.path).unwrap().into_rgb8();
        println!(
            "{} pages, first decoded page {} × {}, order {:x}, RGB {:x}",
            chapter.pages().len(),
            page.width,
            page.height,
            md5::compute(chapter.pages().join("\n")),
            md5::compute(pixels.as_raw()),
        );
    }

    fn stripe_fixture() -> Vec<u8> {
        let raw = RgbImage::from_fn(2, 13, |_, y| image::Rgb([y as u8, 0, 0]));
        let mut output = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(raw)
            .write_to(&mut output, ImageFormat::Png)
            .unwrap();
        output.into_inner()
    }

    #[test]
    fn chapter_retry_only_for_metadata_endpoint() {
        for failed_path in ["/setting", "/chapter?", "/chapter_view_template?"] {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            let origin = format!("http://{}/", listener.local_addr().unwrap());
            let server = thread::spawn(move || {
                for connection in listener.incoming().take(3) {
                    let mut socket = connection.unwrap();
                    let mut reader = BufReader::new(&mut socket);
                    let mut first = String::new();
                    reader.read_line(&mut first).unwrap();
                    let mut timestamp = String::new();
                    for line in reader.lines() {
                        let line = line.unwrap();
                        if line.is_empty() { break }
                        if let Some(value) = line.strip_prefix("tokenparam: ") {
                            timestamp = value.split(',').next().unwrap().to_owned();
                        }
                    }
                    if first.starts_with(&format!("GET {failed_path}")) {
                        write!(socket, "HTTP/1.1 500 Failure\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").unwrap();
                        break;
                    }
                    let value = if first.starts_with("GET /setting") { "{}" } else { CHAPTER };
                    let payload = encrypted_envelope(value, &timestamp);
                    write!(socket, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", payload.len()).unwrap();
                    socket.write_all(&payload).unwrap();
                }
            });
            let client = ReaderClient::new(&origin, &origin, None).unwrap();
            let error = client.chapter(438516, 438516).unwrap_err();
            if failed_path == "/chapter?" {
                assert!(matches!(error, ReaderError::ChapterData(inner) if matches!(*inner, ReaderError::Http(500))));
            } else {
                assert!(matches!(error, ReaderError::Http(500)));
            }
            server.join().unwrap();
        }
    }

    #[test]
    fn route_probes_require_valid_business_responses() {
        for (api, status, body, succeeds) in [
            (true, 200, r#"{"content":[]}"#, true),
            (true, 200, r#"{"other":[]}"#, false),
            (true, 200, r#"{"content":[{"id":0,"name":"x"}]}"#, false),
            (true, 500, "", false),
            (true, 429, "", false),
            (false, 200, "png", true),
            (false, 200, "<html>error</html>", false),
        ] {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            let origin = format!("http://{}/", listener.local_addr().unwrap());
            let server = thread::spawn(move || {
                for connection in listener.incoming().take(if api { 2 } else { 1 }) {
                    let mut socket = connection.unwrap();
                    let mut reader = BufReader::new(&mut socket);
                    let mut first = String::new();
                    reader.read_line(&mut first).unwrap();
                    let setting = first.starts_with("GET /setting ");
                    assert!(setting || first.starts_with(if api { "GET /categories/filter?" } else { "GET /media/photos/438516/00001.webp " }));
                    let mut stamp = String::new();
                    for line in reader.lines() {
                        let line = line.unwrap();
                        if line.is_empty() { break; }
                        if let Some(v) = line.strip_prefix("tokenparam: ") { stamp = v.split(',').next().unwrap().to_owned(); }
                    }
                    let code = if setting { 200 } else { status };
                    let bytes = if setting { encrypted_envelope("{}", &stamp) }
                        else if api { encrypted_envelope(body, &stamp) }
                        else if body == "png" { stripe_fixture() } else { body.as_bytes().to_vec() };
                    write!(socket,"HTTP/1.1 {code} Test\r\nContent-Length: {}\r\nRetry-After: 30\r\nConnection: close\r\n\r\n",bytes.len()).unwrap();
                    socket.write_all(&bytes).unwrap();
                }
            });
            let client = ReaderClient::new(&origin, &origin, None).unwrap();
            let result = client.probe_route(if api { RouteKind::Api } else { RouteKind::Images }, tempfile::tempdir().unwrap().path());
            assert_eq!(result.is_ok(), succeeds);
            if status == 429 { assert!(matches!(result, Err(ReaderError::RateLimited(Some(v))) if v == "30")); }
            server.join().unwrap();
        }
    }

    #[test]
    fn fresh_login_discards_anonymous_avs_and_restores_server_cookie() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin = format!("http://{}/", listener.local_addr().unwrap());
        let server = thread::spawn(move || {
            for step in 0..3 {
                let (mut socket, _) = listener.accept().unwrap();
                let mut reader = BufReader::new(&mut socket);
                let mut first = String::new();
                reader.read_line(&mut first).unwrap();
                let mut stamp = String::new();
                let mut cookie = String::new();
                let mut len = 0;
                for line in reader.by_ref().lines() {
                    let line = line.unwrap();
                    if line.is_empty() { break; }
                    if let Some(v) = line.strip_prefix("tokenparam: ") { stamp = v.split(',').next().unwrap().to_owned(); }
                    if let Some(v) = line.strip_prefix("cookie: ") { cookie = v.to_owned(); }
                    if let Some(v) = line.strip_prefix("content-length: ") { len = v.parse().unwrap(); }
                }
                reader.read_exact(&mut vec![0; len]).unwrap();
                let (value, headers) = match step {
                    0 => ("{}", "Set-Cookie: AVS=anonymous; Path=/\r\nSet-Cookie: site=keep; Path=/\r\n"),
                    1 => {
                        assert!(first.starts_with("POST /login "));
                        assert!(cookie.contains("site=keep"));
                        assert!(!cookie.contains("AVS="), "login sent a previous AVS");
                        (r#"{"uid":7,"username":"fixture","s":"valid"}"#,
                         "Set-Cookie: AVS=valid; Max-Age=604800; Path=/; HttpOnly\r\nSet-Cookie: AVS=obsolete; Path=/favorite\r\n")
                    }
                    _ => {
                        assert!(first.starts_with("GET /favorite?"));
                        assert_eq!(cookie.split("; ").filter(|c| c.starts_with("AVS=")).collect::<Vec<_>>(), ["AVS=valid"]);
                        assert!(cookie.contains("site=keep"));
                        (r#"{"list":[],"total":0}"#, "")
                    }
                };
                let bytes = encrypted_envelope(value, &stamp);
                write!(socket, "HTTP/1.1 200 OK\r\n{headers}Content-Length: {}\r\nConnection: close\r\n\r\n", bytes.len()).unwrap();
                socket.write_all(&bytes).unwrap();
            }
        });
        let login = ReaderClient::new(&origin, &origin, None).unwrap();
        let session = login.login("fixture", "test-password").unwrap();
        let serialized = serde_json::to_string(&session).unwrap();
        assert!(serialized.to_lowercase().contains("max-age=604800"));
        let restored = serde_json::from_str(&serialized).unwrap();
        ReaderClient::with_session(&origin, &origin, None, Some(&restored)).unwrap().validate_session().unwrap();
        server.join().unwrap();
    }

    #[test]
    fn authenticated_snapshots_reuse_transport_with_separate_cookies() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin = format!("http://{}/", listener.local_addr().unwrap());
        let server = thread::spawn(move || {
            let (mut socket, _) = listener.accept().unwrap();
            socket.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
            for value in ["first", "second"] {
                let mut reader = BufReader::new(&mut socket);
                let mut first = String::new();
                reader.read_line(&mut first).unwrap();
                let mut stamp = String::new();
                let mut cookie = String::new();
                for line in reader.lines() {
                    let line = line.unwrap();
                    if line.is_empty() { break; }
                    if let Some(v) = line.strip_prefix("tokenparam: ") { stamp = v.split(',').next().unwrap().to_owned(); }
                    if let Some(v) = line.strip_prefix("cookie: ") { cookie = v.to_owned(); }
                }
                assert_eq!(cookie, format!("AVS={value}"));
                let bytes = encrypted_envelope("{}", &stamp);
                write!(socket,"HTTP/1.1 200 OK\r\nContent-Length: {}\r\n\r\n",bytes.len()).unwrap();
                socket.write_all(&bytes).unwrap();
            }
        });
        let session = |cookie: &str| AccountSession {
            uid: 1, username: "fixture".into(), origin: origin.clone(), cookies: cookie.into(), cookie_jar: None,
        };
        // Keep both wrappers alive so pool capacity changes in other tests cannot affect this assertion.
        let first = ReaderClient::with_session(&origin,&origin,None,Some(&session("AVS=first"))).unwrap();
        let second = ReaderClient::with_session(&origin,&origin,None,Some(&session("AVS=second"))).unwrap();
        first.read_api("categories",&[]).unwrap();
        second.read_api("categories",&[]).unwrap();
        server.join().unwrap();
    }

    #[test]
    fn album_dates_recommendations_and_default_order_reach_the_bridge() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin = format!("http://{}/", listener.local_addr().unwrap());
        let server = thread::spawn(move || {
            for (expected, value) in [
                ("/setting", "{}"),
                ("/album?id=42", r#"{"id":42,"name":"fixture","series":[],"addtime":"1700000000","works":["work"],"actors":["actor"],"total_views":"75012196","likes":"0","total_photos":10216,"comment_total":"16928","liked":false,"update_at":1701000000000,"related_list":[{"id":"43","name":"next"}]}"#),
                ("/categories/filter?", r#"{"content":[],"total":0}"#),
            ] {
                let mut socket = listener.accept().unwrap().0;
                socket.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
                let mut input = BufReader::new(&mut socket);
                let mut request = String::new();
                let mut timestamp = String::new();
                loop {
                    let mut line = String::new();
                    input.read_line(&mut line).unwrap();
                    if line == "\r\n" || line.is_empty() { break }
                    if let Some(value) = line.strip_prefix("tokenparam: ") {
                        timestamp = value.split(',').next().unwrap().to_owned();
                    }
                    request.push_str(&line);
                }
                assert!(request.starts_with(&format!("GET {expected}")));
                if expected.starts_with("/categories") { assert!(request.lines().next().unwrap().contains("&o=")); }
                let payload = encrypted_envelope(value, &timestamp);
                write!(socket, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", payload.len()).unwrap();
                socket.write_all(&payload).unwrap();
            }
        });
        let client = ReaderClient::new(&origin, &origin, None).unwrap();
        let album = client.album(42).unwrap();
        assert_eq!(album.works, ["work"]);
        assert_eq!(album.actors, ["actor"]);
        assert_eq!(album.liked, Some(false));
        assert_eq!(album.likes.unwrap(), "0");
        assert_eq!(album.total_photos.unwrap(), 10216);
        assert_eq!(album.total_views.unwrap(), "75012196");
        assert_eq!(album.comment_total.unwrap(), "16928");
        assert_eq!(album.updated.unwrap(), serde_json::json!(1701000000000u64));
        assert_eq!(album.related[0].id, 43);
        client.catalog(CatalogFilter::Browse { category: "".into(), period: "a".into() }, 1, "").unwrap();
        server.join().unwrap();
    }

    fn encrypted_envelope(text: &str, time: &str) -> Vec<u8> {
        let key = format!("{:x}", md5::compute(format!("{time}185Hcomic3PAPP7R")));
        let cipher = Aes256::new_from_slice(key.as_bytes()).unwrap();
        let padding = 16 - text.len() % 16;
        let mut bytes = text.as_bytes().to_vec();
        bytes.resize(bytes.len() + padding, padding as u8);
        for block in bytes.as_chunks_mut::<16>().0 {
            cipher.encrypt_block(block.into());
        }
        serde_json::to_vec(&serde_json::json!({"code": 200, "data": STANDARD.encode(bytes)}))
            .unwrap()
    }
}

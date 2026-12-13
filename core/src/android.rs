use crate::reader::{
    AccountSession, CatalogFilter, PageTarget, DEFAULT_API, DEFAULT_IMAGES, DiscussionSession,
    FolderMutation, ReaderClient, ReaderError, RouteKind,
};
use crate::reader::api_timing::RequestTiming;
use jni::JNIEnv;
use jni::objects::{JObject, JString};
use jni::sys::jstring;
use serde::Deserialize;
use serde_json::{Value, json};
use std::path::Path;
use std::sync::{Arc, Mutex};

struct ActiveClient {
    api: String,
    images: String,
    proxy: Option<String>,
    session: Option<AccountSession>,
    client: Arc<ReaderClient>,
}

static CLIENTS: Mutex<Vec<ActiveClient>> = Mutex::new(Vec::new());

enum DispatchError {
    Message(String),
    Api(ReaderError),
}

impl From<String> for DispatchError {
    fn from(message: String) -> Self {
        Self::Message(message)
    }
}

impl From<&str> for DispatchError {
    fn from(message: &str) -> Self {
        Self::Message(message.into())
    }
}

impl DispatchError {
    fn into_json(self) -> Value {
        match self {
            Self::Message(message) => json!({"error": message}),
            Self::Api(error) => {
                let (cause, chapter_data) = match &error {
                    ReaderError::ChapterData(inner) => (inner.as_ref(), true),
                    other => (other, false),
                };
                let mut failure = match cause {
                    ReaderError::Network(source) if source.is_timeout() => json!({"kind": "timeout"}),
                    ReaderError::ResponseTimeout => json!({"kind": "timeout"}),
                    ReaderError::Network(source) if source.is_connect() => json!({"kind": "connection"}),
                    ReaderError::Network(_) | ReaderError::ResponseBody(_) => json!({"kind": "network"}),
                    ReaderError::Http(status) => json!({"kind": "http", "code": status}),
                    ReaderError::RateLimited(after) => json!({"kind": "http", "code": 429, "retry_after": after}),
                    ReaderError::Service(code) => json!({"kind": "service", "code": code}),
                    ReaderError::Authentication => json!({"kind": "authentication"}),
                    ReaderError::Response | ReaderError::ResponseTooLarge => json!({"kind": "response"}),
                    _ => json!({"kind": "other"}),
                };
                if chapter_data { failure["stage"] = json!("chapter_data"); }
                json!({"error": error.to_string(), "api_failure": failure})
            }
        }
    }
}

#[derive(Deserialize)]
struct Request {
    budget_ms: Option<u64>,
    api: Option<String>,
    images: Option<String>,
    proxy: Option<String>,
    session: Option<AccountSession>,
    cache_only_retry_after: Option<String>,
    #[serde(flatten)]
    operation: Operation,
}

#[derive(Deserialize)]
#[serde(tag = "method", rename_all = "snake_case")]
enum Operation {
    ProbeRoute { kind: RouteKind, scratch: String },
    RefreshRoutes,
    WeeklyOptions,
    CatalogDirectory,
    Comments {
        album: u64,
        page: u32,
    },
    DiscussionLogin {
        website: String,
        username: String,
        password: String,
    },
    PublishComment {
        website: String,
        web_session: DiscussionSession,
        album: u64,
        text: String,
        reply: Option<u64>,
        author: String,
    },
    DailyCheckInStatus { day: u8 },
    CheckIn { day: u8 },
    Login {
        username: String,
        password: String,
    },
    ValidateSession,
    ToggleFavorite {
        id: u64,
    },
    ManageFolder {
        mutation: FolderMutation,
    },
    Catalog {
        filter: CatalogFilter,
        page: u32,
        order: String,
    },
    Album {
        id: u64,
    },
    Cover {
        id: u64,
        cache: String,
    },
    Avatar {
        name: String,
        cache: String,
    },
    Chapter {
        album: u64,
        chapter: u64,
    },
    Page {
        target: PageTarget,
        cache: String,
    },
}

fn dispatch(request: Request) -> Result<Value, DispatchError> {
    let api = request.api.as_deref().unwrap_or(DEFAULT_API);
    let images = request.images.as_deref().unwrap_or(DEFAULT_IMAGES);
    // Route checks can target a different origin and must never use the account cookie jar.
    match &request.operation {
        Operation::ProbeRoute { kind, scratch } => {
            let client = ReaderClient::new(api, images, request.proxy.as_deref())
                .map_err(DispatchError::Api)?;
            return serde_json::to_value(client.probe_route(*kind, Path::new(scratch)).map_err(DispatchError::Api)?)
                .map_err(|_| "invalid reader response".into());
        }
        Operation::RefreshRoutes => {
            let client = ReaderClient::new(api, images, request.proxy.as_deref())
                .map_err(DispatchError::Api)?;
            return serde_json::to_value(client.refresh_routes())
                .map_err(|_| "invalid reader response".into());
        }
        _ => {}
    }
    if let Operation::Login { username, password } = &request.operation {
        let client = ReaderClient::new(api, images, request.proxy.as_deref())
            .map_err(DispatchError::Api)?;
        return serde_json::to_value(
            client
                .login(username, password)
                .map_err(DispatchError::Api)?,
        )
        .map_err(|_| "invalid reader response".into());
    }
    let client = {
        let mut active = CLIENTS.lock().map_err(|_| "reader unavailable")?;
        if let Some(index) = active.iter().position(|value| {
            value.api == api && value.images == images && value.proxy == request.proxy && value.session == request.session
        }) {
            let entry = active.remove(index);
            let client = Arc::clone(&entry.client);
            active.push(entry);
            client
        } else {
            let client = Arc::new(ReaderClient::with_session(api, images, request.proxy.as_deref(), request.session.as_ref())
                .map_err(DispatchError::Api)?);
            // Drop obsolete session snapshots for this account without affecting in-flight requests.
            active.retain(|entry| !request.session.as_ref().is_some_and(|session|
                entry.session.as_ref().is_some_and(|old| old.uid == session.uid && old.origin == session.origin)));
            if active.len() >= 4 { active.remove(0); }
            active.push(ActiveClient {
                api: api.into(), images: images.into(), proxy: request.proxy, session: request.session, client: Arc::clone(&client),
            });
            client
        }
    };
    let response = match request.operation {
        Operation::ManageFolder { mutation } => {
            client
                .manage_folder(mutation)
                .map_err(DispatchError::Api)?;
            Ok(json!({"success": true}))
        }
        Operation::DiscussionLogin {
            website,
            username,
            password,
        } => serde_json::to_value(
            client
                .discussion_login(&website, &username, &password)
                .map_err(DispatchError::Api)?,
        ),
        Operation::PublishComment {
            website,
            web_session,
            album,
            text,
            reply,
            author,
        } => {
            client
                .publish_comment(&website, &web_session, album, &text, reply, &author)
                .map_err(DispatchError::Api)?;
            Ok(json!({"success": true}))
        }
        Operation::WeeklyOptions => {
            Ok(client.weekly_options().map_err(DispatchError::Api)?)
        }
        Operation::CatalogDirectory => Ok(client
            .catalog_directory()
            .map_err(DispatchError::Api)?),
        Operation::Comments { album, page } => Ok(client
            .comments(album, page)
            .map_err(DispatchError::Api)?),
        Operation::DailyCheckInStatus { day } => {
            Ok(json!({"signed":client.daily_check_in_status(day).map_err(DispatchError::Api)?}))
        }
        Operation::CheckIn { day } => {
            Ok(json!({"message":client.check_in(day).map_err(DispatchError::Api)?}))
        }
        Operation::Login { .. } => return Err("invalid request".into()),
        Operation::ValidateSession => {
            client.validate_session().map_err(DispatchError::Api)?;
            Ok(json!({"valid": true}))
        }
        Operation::ToggleFavorite { id } => {
            Ok(json!({"favorite": client.toggle_favorite(id).map_err(DispatchError::Api)?}))
        }
        Operation::ProbeRoute { .. } | Operation::RefreshRoutes => return Err("invalid request".into()),
        Operation::Catalog {
            filter,
            page,
            order,
        } => {
            serde_json::to_value(client.catalog(filter, page, &order).map_err(DispatchError::Api)?)
        }
        Operation::Album { id } => {
            serde_json::to_value(client.album(id).map_err(DispatchError::Api)?)
        }
        Operation::Cover { id, cache } => Ok(
            json!({"path": client.cover(id, Path::new(&cache), request.cache_only_retry_after.as_deref()).map_err(DispatchError::Api)?}),
        ),
        Operation::Avatar { name, cache } => Ok(
            json!({"path": client.avatar(&name, Path::new(&cache), request.cache_only_retry_after.as_deref()).map_err(DispatchError::Api)?}),
        ),
        Operation::Chapter { album, chapter } => serde_json::to_value(
            client
                .chapter(album, chapter)
                .map_err(DispatchError::Api)?,
        ),
        Operation::Page {
            target,
            cache,
        } => serde_json::to_value(
            client
                .page_target_file(&target, Path::new(&cache), request.cache_only_retry_after.as_deref())
                .map_err(DispatchError::Api)?,
        ),
    };
    response.map_err(|_| "invalid reader response".into())
}

fn response_for(input: &str) -> Value {
    if input.len() > 1024 * 1024 {
        return json!({"error": "request too large"});
    }
    let Ok(request) = serde_json::from_str::<Request>(input) else {
        return json!({"error": "invalid request"});
    };
    let timing = (request.budget_ms.is_some() || matches!(&request.operation,
        Operation::CatalogDirectory | Operation::Album { .. } | Operation::Chapter { .. } |
        Operation::ToggleFavorite { .. } | Operation::ValidateSession |
        Operation::Catalog { filter: CatalogFilter::Browse { .. } | CatalogFilter::Search { .. }, .. }
    )).then(|| RequestTiming::start(request.budget_ms));
    crate::reader::session_jar::take_changes();
    crate::reader::session_jar::take_base();
    let result = dispatch(request);
    // A rejected request can set an anonymous cookie, including during redirects.
    let changes = crate::reader::session_jar::take_changes();
    let base = crate::reader::session_jar::take_base();
    let mut response = match result {
        Ok(value) if !changes.is_empty() => json!({
            "data": value, "cookie_changes": changes, "cookie_base": base
        }),
        Ok(value) => json!({"data": value}),
        Err(error) => error.into_json(),
    };
    if let Some(timing) = timing {
        let (rust, http) = timing.elapsed();
        response["timing"] = json!({"rust_ms": rust.as_millis(), "http_ms": http.as_millis()});
    }
    response
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_jasmine_nativeclient_NativeCore_request(
    mut env: JNIEnv,
    _receiver: JObject,
    request: JString,
) -> jstring {
    let Ok(input) = env
        .get_string(&request)
        .map(|value| value.to_string_lossy().into_owned())
    else {
        return std::ptr::null_mut();
    };
    let response = std::panic::catch_unwind(|| response_for(&input))
        .unwrap_or_else(|_| json!({"error": "reader unavailable"}));
    env.new_string(response.to_string())
        .map(JString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

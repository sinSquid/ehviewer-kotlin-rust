use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::path::Path;

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Site {
    Eh,
    Ex,
}

#[derive(Serialize, Deserialize)]
pub struct Summary {
    pub site: Site,
    pub gid: i64,
    pub token: String,
    pub title: String,
    pub cover: Option<String>,
    pub page_count: Option<i32>,
}
#[derive(Serialize, Deserialize)]
pub struct Listing {
    pub items: Vec<Summary>,
    pub next: Option<String>,
    pub previous: Option<String>,
}
#[derive(Serialize, Deserialize)]
pub struct Preview {
    pub index: i32,
    pub page_token: String,
    pub thumbnail: Option<String>,
}
#[derive(Serialize, Deserialize)]
pub struct Detail {
    pub gallery: Summary,
    pub tags: Vec<String>,
    pub previews: Vec<Preview>,
}
#[derive(Serialize, Deserialize)]
pub struct Image {
    pub index: i32,
    pub url: String,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
enum Operation {
    Initialize { database: String },
    Page { detail: Detail, index: i32 },
}

pub fn request(input: &str) -> Value {
    let Ok(value) = serde_json::from_str::<Value>(input) else {
        return json!({"error":"invalid_request"});
    };
    if value["version"] != crate::VERSION {
        return json!({"error":"version_mismatch"});
    }
    if matches!(
        value["op"].as_str(),
        Some(
            "list"
                | "detail"
                | "image"
                | "link"
                | "signin"
                | "web"
                | "validate"
                | "check_ex"
                | "suggest"
                | "dictionary"
                | "searches"
                | "preview_batch"
                | "reader"
                | "preload"
                | "focus"
                | "page_status"
                | "retry_page"
                | "stop"
                | "quota"
                | "library"
                | "queue_pending"
                | "audit_page"
                | "step"
                | "ack"
                | "cache"
                | "release_image"
                | "promote_page"
                | "network"
                | "diagnose"
        )
    ) {
        return crate::catalog::dispatch(&value);
    }
    match serde_json::from_value(value) {
        Ok(Operation::Initialize { database }) if !database.is_empty() => {
            match crate::storage::open(Path::new(&database)) {
                Ok(_) => json!({"data":{"ready":true}}),
                Err(_) => json!({"error":"storage"}),
            }
        }
        Ok(Operation::Page { detail, index }) => {
            if index < 0 || detail.gallery.page_count.is_some_and(|n| index >= n) {
                return json!({"error":"invalid_page"});
            }
            match detail.previews.iter().find(|p| p.index == index) {
                Some(p) => json!({"data":p}),
                None => json!({"error":"preview_missing"}),
            }
        }
        _ => json!({"error":"invalid_request"}),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn page_bounds_and_optional_fields() {
        let mut req = json!({"version":crate::VERSION,"op":"page","index":0,"detail":{
            "gallery":{"site":"eh","gid":1,"token":"a","title":"A","page_count":1},
            "tags":[],"previews":[{"index":0,"page_token":"b"}]}});
        assert_eq!(request(&req.to_string())["data"]["page_token"], "b");
        req["index"] = json!(1);
        assert_eq!(request(&req.to_string())["error"], "invalid_page");
        req["detail"]["gallery"]["page_count"] = json!(2);
        assert_eq!(request(&req.to_string())["error"], "preview_missing");
        req["detail"]["previews"][0]["index"] = json!(1);
        assert_eq!(request(&req.to_string())["data"]["index"], 1);
        req["version"] = json!(1);
        assert_eq!(request(&req.to_string())["error"], "version_mismatch");
    }
}

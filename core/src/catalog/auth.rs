use super::*;
use reqwest::cookie::{CookieStore, Jar};
use reqwest::header::{LOCATION, SET_COOKIE};

fn redirect(from: &Url, location: &str, status: u16, after_post: bool) -> R<Url> {
    if after_post && matches!(status, 307 | 308) {
        return Err("forum_redirect");
    }
    let next = from.join(location).map_err(|_| "forum_redirect")?;
    if next.origin() != from.origin() || !next.username().is_empty() || next.password().is_some() {
        return Err("forum_redirect");
    }
    Ok(next)
}

// A jar belongs to one attempt. Only the final identity cookies leave this module.
fn exchange(http: &Client, jar: &Jar, mut url: Url, form: &[(String, String)]) -> R<String> {
    for hop in 0..=3 {
        let post = (hop == 0).then_some(form);
        let mut req = match post {
            Some(fields) => http
                .post(url.clone())
                .header("Origin", "https://forums.e-hentai.org")
                .header("Referer", format!("{FORUM}0"))
                .form(fields),
            None => http.get(url.clone()),
        };
        if let Some(cookies) = jar.cookies(&url) {
            req = req.header("Cookie", cookies)
        }
        let res = req.send().map_err(|e| {
            if e.is_timeout() {
                "timeout"
            } else {
                "forum_network"
            }
        })?;
        let status = res.status().as_u16();
        jar.set_cookies(&mut res.headers().get_all(SET_COOKIE).iter(), &url);
        if res
            .headers()
            .get("cf-mitigated")
            .is_some_and(|v| v.as_bytes().eq_ignore_ascii_case(b"challenge"))
        {
            return Err("forum_challenge");
        }
        match status {
            301 | 302 | 303 | 307 | 308 => {
                let loc = res
                    .headers()
                    .get(LOCATION)
                    .and_then(|v| v.to_str().ok())
                    .ok_or("forum_redirect")?;
                url = redirect(&url, loc, status, post.is_some())?;
            }
            429 => return Err("limit"),
            200 | 403 | 503 => {
                let bytes = body(res)?;
                let html = String::from_utf8_lossy(&bytes);
                classify(status, hop, &html)?;
                return Ok(html.into_owned());
            }
            _ => return Err("forum_network"),
        }
    }
    Err("forum_redirect")
}

fn classify(status: u16, hop: usize, html: &str) -> R<()> {
    if html.contains("temporarily banned") {
        return Err("limit");
    }
    let doc = Html::parse_document(html);
    let root = doc.root_element();
    let marker = field(
        root,
        "#challenge-error-title, #challenge-error-text, #challenge-form, #challenge-running",
    )
    .is_some();
    let title = field(root, "title")
        .unwrap_or_default()
        .to_ascii_lowercase();
    let challenge_title =
        title.starts_with("just a moment") || title.contains("security verification");
    let script = html.contains("/cdn-cgi/challenge-platform/") || html.contains("_cf_chl_opt");
    if marker || (challenge_title && script) {
        return Err("forum_challenge");
    }
    match status {
        200 => Ok(()),
        403 if hop == 0 => Err("forum_post_denied"),
        403 => Err("forum_redirect_denied"),
        _ => Err("forum_network"),
    }
}

fn fields(user: &str, password: &str) -> Vec<(String, String)> {
    vec![
        ("referer".into(), format!("{FORUM}0")),
        ("b".into(), String::new()),
        ("bt".into(), String::new()),
        ("UserName".into(), user.into()),
        ("PassWord".into(), password.into()),
        ("CookieDate".into(), "1".into()),
    ]
}

fn authenticated(html: &str, raw: &str) -> R<V> {
    let doc = Html::parse_document(html);
    let success = html.contains("You are now logged in as:")
        || doc.select(&sel("a[href*='CODE=03']")).next().is_some();
    if !success {
        let message = field(doc.root_element(), "h4 + p, span.postcolor")
            .unwrap_or_default()
            .to_ascii_lowercase();
        if [
            "incorrect",
            "wrong password",
            "could not find a member",
            "invalid password",
        ]
        .iter()
        .any(|p| message.contains(p))
        {
            return Err("credentials");
        }
        if !message.is_empty() || doc.select(&sel("input[name=PassWord]")).next().is_some() {
            return Err("forum_denied");
        }
    }
    let cookie = session(raw).map_err(|_| "forum_session")?;
    Ok(json!({"session":cookie}))
}

pub(super) fn signin(v: &V) -> R<V> {
    let jar = Jar::default();
    let login = Url::parse(&format!("{FORUM}1")).unwrap();
    let response = exchange(
        &client(),
        &jar,
        login.clone(),
        &fields(string(v, "user"), string(v, "password")),
    )?;
    let raw = jar.cookies(&login);
    authenticated(
        &response,
        raw.as_ref().and_then(|h| h.to_str().ok()).unwrap_or(""),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn login_chain() {
        use std::{
            io::{BufRead, BufReader, Write},
            net::TcpListener,
        };
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let login =
            Url::parse(&format!("http://{}/login", listener.local_addr().unwrap())).unwrap();
        let server = std::thread::spawn(move || {
            for (step, response) in [
                "302 Found\r\nSet-Cookie: ipb_member_id=1; Path=/\r\nLocation: /finish\r\n\r\n",
                "200 OK\r\nSet-Cookie: ipb_pass_hash=sample; Path=/\r\n\r\nok",
            ]
            .iter()
            .enumerate()
            {
                let (mut socket, _) = listener.accept().unwrap();
                let mut input = BufReader::new(&socket);
                let mut headers = String::new();
                while !headers.ends_with("\r\n\r\n") {
                    assert!(input.read_line(&mut headers).unwrap() > 0)
                }
                assert!(headers.starts_with(["POST /login ", "GET /finish "][step]));
                if step == 0 {
                    let len = headers
                        .to_lowercase()
                        .lines()
                        .find_map(|l| l.strip_prefix("content-length: ")?.parse::<usize>().ok())
                        .unwrap();
                    let mut data = vec![0; len];
                    input.read_exact(&mut data).unwrap();
                    assert_eq!(
                        String::from_utf8(data)
                            .unwrap()
                            .matches("PassWord=")
                            .count(),
                        1
                    );
                }
                if step == 1 {
                    assert!(headers.contains("ipb_member_id=1"))
                }
                write!(socket, "HTTP/1.1 {response}").unwrap();
            }
        });
        let http = Client::builder()
            .no_proxy()
            .redirect(Policy::none())
            .timeout(Duration::from_secs(3))
            .build()
            .unwrap();
        let jar = Jar::default();

        exchange(&http, &jar, login.clone(), &fields("user", "sample")).unwrap();
        server.join().unwrap();
        assert!(session(jar.cookies(&login).unwrap().to_str().unwrap()).is_ok());
    }
    #[test]
    fn distinguishes_challenge_from_ordinary_forum_pages() {
        let normal = r#"<title>Forum</title><script src="/cdn-cgi/challenge-platform/a"></script><p>Verify you are human</p>"#;
        assert_eq!(classify(200, 0, normal), Ok(()));
        assert_eq!(classify(403, 0, normal), Err("forum_post_denied"));
        assert_eq!(classify(403, 1, "Forbidden"), Err("forum_redirect_denied"));
        assert_eq!(
            classify(403, 0, "<form id='challenge-form'></form>"),
            Err("forum_challenge")
        );
        assert_eq!(
            classify(
                503,
                0,
                "<title>Just a moment...</title><script>window._cf_chl_opt={}</script>"
            ),
            Err("forum_challenge")
        );
        assert_eq!(classify(200, 0, "temporarily banned"), Err("limit"));
    }

    #[test]
    fn restrict_redirects() {
        let url = Url::parse(&format!("{FORUM}1")).unwrap();
        assert!(redirect(&url, "/index.php", 302, true).is_ok());
        for target in [
            "//example.org/",
            "http://forums.e-hentai.org/",
            "https://forums.e-hentai.org:8443/",
        ] {
            assert!(redirect(&url, target, 302, true).is_err());
        }
        assert!(redirect(&url, "/index.php", 307, true).is_err());
        assert!(redirect(&url, "/index.php", 308, true).is_err());
    }
    #[test]
    fn forum_result() {
        let f = fields("u", "p");
        assert_eq!(
            f.iter().map(|(key, _)| key.as_str()).collect::<Vec<_>>(),
            ["referer", "b", "bt", "UserName", "PassWord", "CookieDate"]
        );
        let ok = "<p>You are now logged in as: test</p>";
        assert_eq!(authenticated(ok, ""), Err("forum_session"));
        assert!(authenticated(ok, "ipb_member_id=1; ipb_pass_hash=test").is_ok());
        assert_eq!(
            authenticated(
                "<h4>The error returned was:</h4><p>Incorrect password</p>",
                ""
            ),
            Err("credentials")
        );
    }
}

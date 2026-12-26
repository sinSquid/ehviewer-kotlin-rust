use super::*;
use std::error::Error;
use std::time::Instant;

const AGENT: &str =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36";

#[derive(Clone, Default)]
struct Route {
    proxy: Option<Url>,
    exclusions: Vec<String>,
}

impl Route {
    fn parse(v: &V) -> R<Self> {
        let address = string(v, "proxy").trim();
        if address.is_empty() {
            return Ok(Self::default());
        }
        let proxy = Url::parse(address).map_err(|_| "proxy_config")?;
        if !matches!(
            proxy.scheme(),
            "http" | "https" | "socks4" | "socks4a" | "socks5" | "socks5h"
        ) || proxy.host_str().is_none()
            || proxy.port() == Some(0)
            || !proxy.username().is_empty()
            || proxy.password().is_some()
            || !matches!(proxy.path(), "" | "/")
            || proxy.query().is_some()
            || proxy.fragment().is_some()
        {
            return Err("proxy_config");
        }
        let exclusions = v["exclusions"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(V::as_str)
            .map(|s| s.trim().to_ascii_lowercase())
            .collect();
        Ok(Self {
            proxy: Some(proxy),
            exclusions,
        })
    }

    fn for_host(&self, host: &str) -> Option<Url> {
        if self.exclusions.iter().any(|rule| excluded(host, rule)) {
            None
        } else {
            self.proxy.clone()
        }
    }

    fn policy(&self) -> R<Option<reqwest::Proxy>> {
        let Some(proxy) = self.proxy.clone() else {
            return Ok(None);
        };
        let all = reqwest::Proxy::all(proxy).map_err(|_| "proxy_config")?;
        if self.exclusions.is_empty() {
            return Ok(Some(all));
        }
        let route = self.clone();
        Ok(Some(reqwest::Proxy::custom(move |url| {
            route.for_host(url.host_str()?)
        })))
    }

    fn build(&self, timeout: Duration) -> R<Client> {
        let mut builder = Client::builder()
            .no_proxy()
            .redirect(Policy::none())
            .timeout(timeout)
            .connect_timeout(Duration::from_secs(7))
            .user_agent(AGENT);
        if let Some(proxy) = self.policy()? {
            builder = builder.proxy(proxy);
        }
        builder.build().map_err(|_| "proxy_config")
    }

    fn pages(&self, timeout: Duration) -> R<reqwest::Client> {
        let mut builder = reqwest::Client::builder()
            .no_proxy()
            .redirect(Policy::none())
            .timeout(timeout)
            .connect_timeout(Duration::from_secs(7))
            .user_agent(AGENT);
        if let Some(proxy) = self.policy()? {
            builder = builder.proxy(proxy);
        }
        builder.build().map_err(|_| "proxy_config")
    }
}

// Android exclusion entries are host globs. A literal host is an exact match.
fn excluded(host: &str, rule: &str) -> bool {
    let mut parts = rule.split('*');
    let Some(mut rest) = host.strip_prefix(parts.next().unwrap_or_default()) else {
        return false;
    };
    let Some(suffix) = parts.next_back() else {
        return rest.is_empty();
    };
    let Some(middle) = rest.strip_suffix(suffix) else {
        return false;
    };
    rest = middle;
    for part in parts {
        let Some((_, next)) = rest.split_once(part) else {
            return false;
        };
        rest = next;
    }
    true
}

#[derive(Clone)]
struct Http {
    client: Client,
    pages: reqwest::Client,
    route: Route,
    timeout: Duration,
}

static HTTP: LazyLock<Mutex<Http>> = LazyLock::new(|| {
    let route = Route::default();
    let timeout = Duration::from_secs(18);
    Mutex::new(Http {
        client: route.build(timeout).unwrap(),
        pages: route.pages(timeout).unwrap(),
        route,
        timeout,
    })
});

pub(super) fn client() -> Client {
    HTTP.lock().unwrap().client.clone()
}

pub(super) fn page_http() -> (reqwest::Client, Duration) {
    let http = HTTP.lock().unwrap();
    (http.pages.clone(), http.timeout)
}

pub(super) fn configure(v: &V) -> R<V> {
    let route = Route::parse(v)?;
    let timeout = Duration::from_secs(
        string(v, "timeout")
            .parse::<u64>()
            .unwrap_or(18)
            .clamp(5, 90),
    );
    let client = route.build(timeout)?;
    let previous = std::mem::replace(
        &mut *HTTP.lock().unwrap(),
        Http {
            client,
            pages: route.pages(timeout)?,
            route,
            timeout,
        },
    );
    drop(previous);
    Ok(json!({}))
}

pub(super) fn classify(err: reqwest::Error) -> &'static str {
    if err.is_timeout() {
        return "timeout";
    }
    if !err.is_connect() {
        return "network";
    }
    let mut cause = err.source();
    while let Some(e) = cause {
        // Classify locally. Error strings may contain the entire request URL.
        let message = e.to_string().to_ascii_lowercase();
        if message.contains("dns error")
            || message.contains("failed to lookup")
            || message.contains("name or service not known")
            || message.contains("no address associated")
        {
            return "dns";
        }
        if message.contains("certificate")
            || message.contains("tls")
            || message.contains("handshake")
        {
            return "tls";
        }
        if message.contains("tunnel") || message.contains("proxy") {
            return "proxy_connect";
        }
        cause = e.source();
    }
    if err
        .url()
        .and_then(Url::host_str)
        .is_some_and(|host| HTTP.lock().unwrap().route.for_host(host).is_some())
    {
        "proxy_connect"
    } else {
        "tcp"
    }
}

// Opt-in, unauthenticated probe of the current site's root. No gallery URL or
// account data enters the report. Production requests still use reqwest.
pub(super) fn diagnose(base: &'static str) -> R<V> {
    let http = HTTP.lock().unwrap().clone();
    let host = if base == EX {
        "exhentai.org"
    } else {
        "e-hentai.org"
    };
    let proxy = http.route.for_host(host);
    let mut result = json!({"proxied":proxy.is_some()});
    if let Err(code) = probe(&http, host, proxy.as_ref(), &mut result) {
        result["failure"] = json!(code);
    }
    Ok(result)
}

fn probe(http: &Http, host: &'static str, proxy: Option<&Url>, report: &mut V) -> R<()> {
    use std::io::{BufRead, BufReader, Write};
    use std::net::{TcpStream, ToSocketAddrs};

    // Leave HTTPS and SOCKS handshakes to reqwest. Their individual phases
    // are opaque, so only report the elapsed time to response headers.
    if proxy.is_some_and(|p| p.scheme() != "http") {
        let start = Instant::now();
        let r = http
            .client
            .head(format!("https://{host}/"))
            .send()
            .map_err(classify)?;
        report["headersMs"] = json!(start.elapsed().as_millis());
        report["status"] = json!(r.status().as_u16());
        return Ok(());
    }
    let (peer, port) = match proxy {
        Some(p) => (
            p.host_str().ok_or("proxy_config")?.trim_matches(['[', ']']),
            p.port_or_known_default().ok_or("proxy_config")?,
        ),
        None => (host, 443),
    };
    let start = Instant::now();
    let addresses = (peer, port)
        .to_socket_addrs()
        .map_err(|_| "dns")?
        .filter(|a| !a.ip().is_unspecified())
        .collect::<Vec<_>>();
    report["dnsMs"] = json!(start.elapsed().as_millis());
    if addresses.is_empty() {
        return Err("dns");
    }
    let tcp = Instant::now();
    let mut socket = addresses
        .iter()
        .find_map(|address| {
            let remaining = http.timeout.checked_sub(start.elapsed())?;
            TcpStream::connect_timeout(address, remaining.min(Duration::from_secs(7))).ok()
        })
        .ok_or(if proxy.is_some() {
            "proxy_connect"
        } else {
            "tcp"
        })?;
    report["tcpMs"] = json!(tcp.elapsed().as_millis());
    socket
        .set_read_timeout(Some(http.timeout))
        .map_err(|_| "tcp")?;
    socket
        .set_write_timeout(Some(http.timeout))
        .map_err(|_| "tcp")?;
    if proxy.is_some() {
        let tunnel = Instant::now();
        write!(
            socket,
            "CONNECT {host}:443 HTTP/1.1\r\nHost: {host}:443\r\n\r\n"
        )
        .map_err(|_| "proxy_connect")?;
        let mut reader = BufReader::new((&socket).take(16384));
        let mut line = String::new();
        reader.read_line(&mut line).map_err(|_| "proxy_connect")?;
        if line.split_whitespace().nth(1) != Some("200") {
            return Err("proxy_connect");
        }
        loop {
            line.clear();
            if reader.read_line(&mut line).map_err(|_| "proxy_connect")? == 0 {
                return Err("proxy_connect");
            }
            if line == "\r\n" || line == "\n" {
                break;
            }
        }
        report["tunnelMs"] = json!(tunnel.elapsed().as_millis());
    }
    let roots = rustls::RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let config = rustls::ClientConfig::builder()
        .with_root_certificates(roots)
        .with_no_client_auth();
    let mut tls =
        rustls::ClientConnection::new(Arc::new(config), host.try_into().map_err(|_| "tls")?)
            .map_err(|_| "tls")?;
    let handshake = Instant::now();
    tls.complete_io(&mut socket).map_err(|_| "tls")?;
    report["tlsMs"] = json!(handshake.elapsed().as_millis());
    let mut stream = rustls::Stream::new(&mut tls, &mut socket);
    let request = Instant::now();
    write!(
        stream,
        "HEAD / HTTP/1.1\r\nHost: {host}\r\nUser-Agent: {AGENT}\r\nConnection: close\r\n\r\n"
    )
    .map_err(|_| "http")?;
    stream.flush().map_err(|_| "http")?;
    let mut reader = BufReader::new(stream.take(1024));
    if reader.fill_buf().map_err(|_| "http")?.is_empty() {
        return Err("http");
    }
    report["firstByteMs"] = json!(request.elapsed().as_millis());
    let mut status = String::new();
    reader.read_line(&mut status).map_err(|_| "http")?;
    let code = status
        .split_whitespace()
        .nth(1)
        .and_then(|v| v.parse::<u16>().ok())
        .ok_or("http")?;
    report["status"] = json!(code);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;

    #[test]
    fn android_exclusions_match_full_hosts() {
        let route = Route::parse(&json!({"proxy":"http://127.0.0.1:8080",
            "exclusions":["*.Example.org","ehgt.org","img*.test","localhost"]}))
        .unwrap();
        for host in ["img.example.org", "ehgt.org", "img2.test", "localhost"] {
            assert!(route.for_host(host).is_none());
        }
        for host in [
            "e-hentai.org",
            "example.org",
            "i.ehgt.org",
            "ehgt.org.invalid",
            "myimg2.test",
        ] {
            assert!(route.for_host(host).is_some());
        }
        assert!(Route::parse(&json!({"proxy":"http://user:pass@localhost:8000"})).is_err());
        assert!(Route::parse(&json!({"proxy":"file:///tmp/bad"})).is_err());
    }

    #[test]
    fn https_tunnels_through_selected_endpoint_without_origin_dns() {
        for exclusions in [json!([]), json!(["*.excluded.invalid"])] {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            let proxy = format!("http://{}", listener.local_addr().unwrap());
            let route = Route::parse(&json!({"proxy":proxy,"exclusions":exclusions})).unwrap();
            let http = route.build(Duration::from_secs(2)).unwrap();
            let async_reader = route.pages(Duration::from_secs(2)).unwrap();
            let call = std::thread::spawn(move || {
                if route.exclusions.is_empty() {
                    http.get("https://gallery.invalid/").send().is_err()
                } else {
                    tokio::runtime::Builder::new_current_thread()
                        .enable_all()
                        .build()
                        .unwrap()
                        .block_on(async {
                            async_reader
                                .get("https://gallery.invalid/")
                                .send()
                                .await
                                .is_err()
                        })
                }
            });
            listener.set_nonblocking(true).unwrap();
            let start = Instant::now();
            let mut stream = loop {
                if let Ok((stream, _)) = listener.accept() {
                    break stream;
                }
                assert!(
                    start.elapsed() < Duration::from_secs(3),
                    "proxy was not contacted"
                );
                std::thread::sleep(Duration::from_millis(5));
            };
            stream.set_nonblocking(false).unwrap();
            stream
                .set_read_timeout(Some(Duration::from_secs(2)))
                .unwrap();
            let mut line = String::new();
            BufReader::new(&stream).read_line(&mut line).unwrap();
            assert!(line.starts_with("CONNECT gallery.invalid:443 "));
            stream
                .write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
                .unwrap();
            assert!(call.join().unwrap());
        }
    }

    #[test]
    fn excluded_host_and_direct_mode_reach_origin() {
        for proxied in [false, true] {
            let origin = TcpListener::bind("127.0.0.1:0").unwrap();
            let proxy = TcpListener::bind("127.0.0.1:0").unwrap();
            let route = if proxied {
                Route::parse(&json!({"proxy":format!("http://{}",proxy.local_addr().unwrap()),"exclusions":["127.0.0.1"]})).unwrap()
            } else {
                Route::default()
            };
            let http = route.build(Duration::from_secs(2)).unwrap();
            let url = format!("http://{}/probe", origin.local_addr().unwrap());
            let handler = std::thread::spawn(move || {
                origin.set_nonblocking(true).unwrap();
                let started = Instant::now();
                while started.elapsed() < Duration::from_secs(3) {
                    if let Ok((mut stream, _)) = origin.accept() {
                        stream.set_nonblocking(false).unwrap();
                        stream
                            .set_read_timeout(Some(Duration::from_secs(2)))
                            .unwrap();
                        let mut line = String::new();
                        BufReader::new(&stream).read_line(&mut line).unwrap();
                        assert!(line.starts_with("GET /probe "));
                        stream
                            .write_all(b"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
                            .unwrap();
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(5));
                }
                panic!("origin not contacted");
            });
            assert_eq!(http.get(url).send().unwrap().status(), 204);
            handler.join().unwrap();
        }
    }

    #[test]
    #[ignore = "live, anonymous connection diagnostics"]
    fn live_probe() {
        let result = diagnose(EH).unwrap();
        assert!(result["status"].is_number(), "{result}");
        for field in ["dnsMs", "tcpMs", "tlsMs", "firstByteMs"] {
            assert!(result[field].is_number());
        }
    }
}

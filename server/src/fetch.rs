// server/src/fetch.rs
//
// `/api/fetch?url=…`: what the interface in the browser cannot ask for itself. A page cannot read an
// answer from another site that sends no CORS headers (most of what the other platforms ask directly:
// lyrics, covers, the audio sources), cannot set `User-Agent` or `Cookie`, and a YouTube stream is tied to
// the address that asked for it, which is this server's.
//
// A door like the others, so counted (docs serie-4.x/28 §5). It answers only a session, like everything
// but `/healthz` and `/login`; its cookie is `SameSite=Strict`, so no other site can spend it; and it does
// not reach this machine's own loopback, where the core's server is: that one is `/api/stream`'s, and
// only its stream path. That holds for where the request ends up, not only for the URL asked for: every
// redirect is judged again, and a name is refused by the addresses it resolves to (`client`). The LAN it
// does reach, because the user's own Subsonic server lives there.

use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;

use axum::body::{Body, Bytes};
use axum::extract::{Query, State};
use axum::http::{header, HeaderMap, HeaderName, HeaderValue, Method, StatusCode};
use axum::response::{IntoResponse, Response};

use crate::App;

/// Whether an address is one this server fetches from: not this machine, nor the link-local range, where
/// a cloud machine's metadata service hands out its credentials.
fn reachable(ip: IpAddr) -> bool {
    let ip = ip.to_canonical();
    let link_local = match ip {
        IpAddr::V4(v4) => v4.is_link_local(),
        IpAddr::V6(v6) => (v6.segments()[0] & 0xffc0) == 0xfe80,
    };
    !ip.is_loopback() && !ip.is_unspecified() && !link_local
}

/// Resolves names as the system does and drops the addresses [`reachable`] refuses, so the client connects
/// to exactly what was judged: a name that points here is no way in.
struct Judged;

impl reqwest::dns::Resolve for Judged {
    fn resolve(&self, name: reqwest::dns::Name) -> reqwest::dns::Resolving {
        Box::pin(async move {
            let found: Vec<SocketAddr> =
                tokio::net::lookup_host((name.as_str(), 0)).await?.filter(|a| reachable(a.ip())).collect();
            if found.is_empty() {
                return Err("the name leads to no address this server fetches from".into());
            }
            Ok(Box::new(found.into_iter()) as reqwest::dns::Addrs)
        })
    }
}

/// The client behind `/api/fetch`: it follows redirects, as the platforms' clients do, each one judged as
/// the first URL was.
pub fn client() -> reqwest::Result<reqwest::Client> {
    // Through a proxy the names are its to look up, so there only the addresses written as such are judged here, and the names
    // of this machine; and what that proxy reaches at home is the proxy's.
    core_engine::proxy::through(builder()).build()
}

fn builder() -> reqwest::ClientBuilder {
    reqwest::Client::builder()
        .dns_resolver(Arc::new(Judged))
        .redirect(reqwest::redirect::Policy::custom(|attempt| {
            if attempt.previous().len() >= 10 {
                attempt.error("too many redirects")
            } else if allowed(attempt.url()) {
                attempt.follow()
            } else {
                attempt.error("redirected to an address this server does not fetch from")
            }
        }))
}

/// What someone else's bytes are served with: opened as a page they run nothing and belong to no origin,
/// ours least of all.
pub const SANDBOX: &str = "sandbox; default-src 'none'";

/// Whether [url] may be asked for: http or https, and not this machine.
pub fn allowed(url: &reqwest::Url) -> bool {
    if !matches!(url.scheme(), "http" | "https") {
        return false;
    }
    match url.host() {
        Some(url::Host::Domain(name)) => !name.eq_ignore_ascii_case("localhost") && !name.to_ascii_lowercase().ends_with(".localhost"),
        Some(url::Host::Ipv4(ip)) => reachable(IpAddr::V4(ip)),
        Some(url::Host::Ipv6(ip)) => reachable(IpAddr::V6(ip)),
        None => false,
    }
}

/// What the page wants sent that it cannot send itself: `X-Rustify-Headers`, a JSON object.
fn asked_headers(headers: &HeaderMap) -> Vec<(HeaderName, HeaderValue)> {
    let Some(text) = headers.get("x-rustify-headers").and_then(|v| v.to_str().ok()) else {
        return Vec::new();
    };
    let Ok(serde_json::Value::Object(asked)) = serde_json::from_str::<serde_json::Value>(text) else {
        return Vec::new();
    };
    asked
        .iter()
        .filter_map(|(name, value)| {
            let name = HeaderName::from_bytes(name.as_bytes()).ok()?;
            let value = HeaderValue::from_str(value.as_str()?).ok()?;
            Some((name, value))
        })
        .collect()
}

pub async fn forward(
    State(app): State<App>,
    method: Method,
    Query(query): Query<HashMap<String, String>>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let Some(url) = query.get("url").and_then(|u| reqwest::Url::parse(u).ok()).filter(allowed) else {
        return (StatusCode::BAD_REQUEST, "not a URL this server fetches").into_response();
    };
    let mut request = app.fetcher.request(method, url.clone());
    for name in [header::RANGE, header::CONTENT_TYPE, header::ACCEPT] {
        if let Some(value) = headers.get(&name) {
            request = request.header(name, value.clone());
        }
    }
    for (name, value) in asked_headers(&headers) {
        request = request.header(name, value);
    }
    if !body.is_empty() {
        request = request.body(body);
    }
    let upstream = match request.send().await {
        Ok(upstream) => upstream,
        Err(e) => {
            // The query holds tokens; the host is all a log needs.
            tracing::warn!("fetch {}: {}", url.host_str().unwrap_or("?"), e.without_url());
            return StatusCode::BAD_GATEWAY.into_response();
        }
    };
    let mut answer = Response::builder().status(upstream.status()).header(header::CONTENT_SECURITY_POLICY, SANDBOX);
    for name in [
        header::CONTENT_TYPE,
        header::CONTENT_LENGTH,
        header::CONTENT_RANGE,
        header::ACCEPT_RANGES,
        header::ETAG,
        header::LAST_MODIFIED,
        header::RETRY_AFTER,
    ] {
        if let Some(value) = upstream.headers().get(&name) {
            answer = answer.header(name, value.clone());
        }
    }
    answer
        .body(Body::from_stream(upstream.bytes_stream()))
        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn url(s: &str) -> reqwest::Url {
        reqwest::Url::parse(s).unwrap()
    }

    #[test]
    fn this_machine_is_out_of_reach_and_the_lan_is_not() {
        for ok in ["https://lrclib.net/api", "http://192.168.1.10:4533/rest/ping.view", "http://nas.local/x", "https://[2606:4700::1111]/"] {
            assert!(allowed(&url(ok)), "{ok}");
        }
        for no in [
            "http://127.0.0.1:8484/api/call/x",
            "http://127.1.2.3/",
            "http://localhost/",
            "http://LOCALHOST:1/",
            "http://a.localhost/",
            "http://0.0.0.0/",
            "http://[::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://169.254.169.254/latest/meta-data/",
            "http://[fe80::1]/",
            "file:///etc/passwd",
            "ftp://example.com/",
        ] {
            assert!(!allowed(&url(no)), "{no}");
        }
    }

    #[tokio::test]
    async fn a_name_or_a_redirect_that_leads_back_here_is_refused() {
        use std::error::Error as _;
        // A stand-in for the core's own server, which would answer anyone on this machine.
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move { axum::serve(listener, axum::Router::new().fallback(|| async { "in" })).await });

        // `localhost` is refused by name in `allowed`; here the client alone meets it, as it would a
        // public name whose record says 127.0.0.1.
        let refused = builder().no_proxy().build().unwrap().get(format!("http://localhost:{port}/")).send().await.unwrap_err();
        let mut why = refused.source();
        let mut chain = String::new();
        while let Some(e) = why {
            chain.push_str(&e.to_string());
            why = e.source();
        }
        assert!(chain.contains("no address this server fetches from"), "{chain}");

        // The redirecting server is reached by pinning its name, past the resolver, as if it were outside.
        let hop = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let at = hop.local_addr().unwrap();
        let to = format!("http://127.0.0.1:{port}/");
        tokio::spawn(async move {
            axum::serve(hop, axum::Router::new().fallback(move || async move { axum::response::Redirect::temporary(&to) })).await
        });
        let answer = builder().no_proxy().resolve("outside.test", at).build().unwrap().get(format!("http://outside.test:{}/", at.port())).send().await;
        assert!(answer.unwrap_err().is_redirect());
    }

    #[test]
    fn the_headers_a_page_cannot_set_are_read_and_nonsense_is_dropped() {
        let mut headers = HeaderMap::new();
        headers.insert("x-rustify-headers", HeaderValue::from_static(r#"{"User-Agent":"Rustify","Cookie":"arl=x","bad name":"y","N":1}"#));
        let asked = asked_headers(&headers);
        assert_eq!(asked.len(), 2);
        assert_eq!(asked[0].0, header::COOKIE);
        assert_eq!(asked[1].0, header::USER_AGENT);
        assert!(asked_headers(&HeaderMap::new()).is_empty());
    }
}

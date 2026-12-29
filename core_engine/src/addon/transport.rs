// core_engine/src/addon/transport.rs
//
// Talking to an addon. Two calls, fixed paths, and one struct that is the complete list of what
// leaves the device.

use super::manifest::{Manifest, MAX_MANIFEST_BYTES};
use super::registry::InstalledAddon;
use super::{security, AddonError};
use crate::env::{Env, HttpRequest, Method};
use std::net::SocketAddr;
use url::Url;
use serde::{Deserialize, Serialize};

/// How long an addon has to answer before we move on to the next one in the chain.
///
/// Short on purpose: an addon is one link in a fallback chain, and a slow third party must not be
/// able to hold up playback. Ten seconds is already a long time to stare at a paused player.
pub const ADDON_TIMEOUT_MS: u64 = 10_000;

/// Largest stream answer we will read. It is a small JSON object.
pub const MAX_ANSWER_BYTES: usize = 16 * 1024;

/// **Everything an addon is told about a track. This struct is the privacy contract.**
///
/// It is a struct rather than a bag of query parameters precisely so it can be read at a glance,
/// shown to the user in the install dialog, and reviewed when it changes.
///
/// What is deliberately *not* here, and must never be added: the Spotify access token, the `sp_dc`
/// cookie, the account id, the user's library, what else is in the queue, or anything identifying
/// the device. An addon resolves audio for one song; it has no business knowing who is asking.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TrackQuery {
    /// `spotify`, `ytm`, `isrc`, `local` -- from `TrackId::kind`.
    pub kind: String,
    /// The id within that kind. For `local` this is **not** sent; see [`TrackQuery::is_sendable`].
    pub id: String,
    pub title: String,
    pub artists: Vec<String>,
    pub duration_ms: u32,
    /// Recording identifier, when Spotify gave us one. The most precise thing an addon can match on.
    pub isrc: String,
}

impl TrackQuery {
    /// Whether this query may be sent to a third party at all.
    ///
    /// A `local` track is a file on the user's device: its "id" is a `content://` URI naming their
    /// storage layout, and there is nothing an addon could do with it anyway. Sending it would be
    /// leaking the shape of someone's phone to a third party for no benefit.
    pub fn is_sendable(&self) -> bool {
        self.kind != "local" && !(self.id.is_empty() && self.isrc.is_empty())
    }

    fn to_query_string(&self) -> String {
        let mut out = String::new();
        let mut push = |key: &str, value: &str| {
            if value.is_empty() {
                return;
            }
            if !out.is_empty() {
                out.push('&');
            }
            out.push_str(key);
            out.push('=');
            out.push_str(&urlencoding::encode(value));
        };
        push("kind", &self.kind);
        push("id", &self.id);
        push("title", &self.title);
        push("artist", &self.artists.join(", "));
        push("isrc", &self.isrc);
        if self.duration_ms > 0 {
            if !out.is_empty() {
                out.push('&');
            }
            out.push_str(&format!("duration_ms={}", self.duration_ms));
        }
        out
    }
}

/// What an addon answers with when it can resolve a track.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StreamAnswer {
    pub url: String,
    #[serde(default)]
    pub mime: Option<String>,
    /// Epoch millis. Resolved URLs expire -- a googlevideo one lasts about six hours.
    #[serde(default, rename = "expiresAtMs")]
    pub expires_at_ms: Option<i64>,
}


/// Resolves the host of `url`, refuses anything private, and returns what to pin the connection to.
///
/// This is the whole of the DNS-rebinding defence, and the reason it is a separate step rather than
/// something the HTTP client does: between "the name looked fine" and "the socket connected" there
/// used to be a second lookup nobody checked. Now there is one lookup, it is checked, and the
/// connection goes to what was checked.
async fn approved_addresses<E: Env>(url: &Url) -> Result<Vec<SocketAddr>, AddonError> {
    let host = url
        .host_str()
        .ok_or_else(|| AddonError::Refused("no host".into()))?;
    let port = url.port_or_known_default().unwrap_or(443);

    // A literal address in the URL was already judged by `check_host`; there is nothing to resolve
    // and nothing a resolver could change afterwards.
    if let Ok(ip) = host.parse::<std::net::IpAddr>() {
        return Ok(vec![SocketAddr::new(ip, port)]);
    }

    let addrs = E::resolve_host(host, port)
        .await
        .map_err(|e| AddonError::Unreachable(e.to_string()))?;
    security::check_addresses(host, &addrs)?;
    Ok(addrs)
}

/// How many times an answer may say "it is over there".
const HOPS: usize = 5;

/// A request to somewhere a third party chose. `allowed` judges every address on the way (the second argument is
/// false for the first and true for where it was sent on to), each name is resolved once and pinned to what was
/// approved, and no more than `most` bytes are read. Answers the status and the body.
pub(crate) async fn careful<E: Env>(
    mut req: HttpRequest,
    most: usize,
    allowed: impl Fn(&Url, bool) -> Result<(), AddonError>,
) -> Result<(u16, Vec<u8>), AddonError> {
    for hop in 0..=HOPS {
        let url = Url::parse(&req.url).map_err(|e| AddonError::InvalidUrl(e.to_string()))?;
        allowed(&url, hop > 0)?;
        req.pin_to = approved_addresses::<E>(&url).await?;
        let (head, mut body) = E::fetch_stream(req.clone()).await?;
        if let (301 | 302 | 303 | 307 | 308, Some(to)) = (head.status, head.header("Location")) {
            let to = url.join(to).map_err(|e| AddonError::InvalidUrl(e.to_string()))?;
            if to.host_str() != url.host_str() {
                // What was meant for one is not shown to another.
                req.headers.retain(|(name, _)| !["authorization", "cookie"].contains(&name.to_ascii_lowercase().as_str()));
            }
            if head.status < 307 && req.method != Method::Head {
                req.method = Method::Get;
                req.body = None;
            }
            req.url = to.into();
            continue;
        }
        let mut read = Vec::new();
        while let Some(chunk) = std::future::poll_fn(|cx| body.poll_chunk(cx)).await {
            read.extend_from_slice(&chunk?);
            if read.len() > most {
                return Err(AddonError::Protocol("answer too large".into()));
            }
        }
        return Ok((head.status, read));
    }
    Err(AddonError::Unreachable("sent from one address to another too many times".into()))
}

/// An add-on's own addresses: where it was installed from, and from there only to public ones.
fn an_addons(url: &Url, sent_on: bool) -> Result<(), AddonError> {
    if sent_on { security::validate_stream_url(url.as_str()) } else { security::validate_addon_url(url.as_str()) }.map(|_| ())
}

/// Fetches and validates an addon's manifest. This is what "install by URL" runs.
pub async fn fetch_manifest<E: Env>(base_url: &str) -> Result<(Manifest, String), AddonError> {
    let base = security::validate_addon_url(base_url)?;
    let normalised = normalise_base(base.as_str());
    let manifest_url = format!("{normalised}/manifest.json");

    let request = HttpRequest::get(manifest_url.as_str()).header("Accept", "application/json").timeout_ms(ADDON_TIMEOUT_MS);
    let (status, body) = careful::<E>(request, MAX_MANIFEST_BYTES, an_addons).await?;
    if !(200..300).contains(&status) {
        return Err(AddonError::Unreachable(format!("manifest request answered {status}")));
    }

    let manifest = Manifest::parse(&body)?;
    Ok((manifest, normalised))
}

/// Asks an addon to resolve a track.
///
/// `Ok(None)` means the addon answered and does not have it -- a normal outcome that should move the
/// chain on to the next provider without logging an error.
pub async fn resolve_stream<E: Env>(
    addon: &InstalledAddon,
    query: &TrackQuery,
) -> Result<Option<StreamAnswer>, AddonError> {
    if !query.is_sendable() {
        return Ok(None);
    }
    if !addon.manifest.handles_kind(&query.kind) {
        return Ok(None);
    }

    let url = format!("{}/stream?{}", addon.base_url, query.to_query_string());
    // Re-checked on every call, not just at install: an add-on installed a month ago can have its
    // name pointed somewhere else since, and this is the request that carries the query.
    let request = HttpRequest::get(url.as_str()).header("Accept", "application/json").timeout_ms(ADDON_TIMEOUT_MS);
    let (status, body) = careful::<E>(request, MAX_ANSWER_BYTES, an_addons).await?;
    if status == 404 || status == 204 {
        return Ok(None);
    }
    if !(200..300).contains(&status) {
        return Err(AddonError::Unreachable(format!("stream request answered {status}")));
    }

    let answer: StreamAnswer = serde_json::from_slice(&body)
        .map_err(|e| AddonError::Protocol(format!("could not read the answer: {e}")))?;

    // The addon's own URL was checked at install time; this one arrives at play time and is checked
    // every time, because it is the one that gets handed to the player.
    security::validate_stream_url(&answer.url)?;
    Ok(Some(answer))
}

/// Trailing slashes are stripped so `{base}/manifest.json` never becomes `{base}//manifest.json`.
fn normalise_base(url: &str) -> String {
    url.trim_end_matches('/').to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    const MANIFEST: &str = r#"{"id":"org.example.b","version":"1","name":"Example","resources":["stream"]}"#;

    fn query() -> TrackQuery {
        TrackQuery {
            kind: "spotify".into(),
            id: "4uLU6hMCjMI75M1A2tKUQC".into(),
            title: "A song".into(),
            artists: vec!["An artist".into()],
            duration_ms: 210_000,
            isrc: "USUM71700966".into(),
        }
    }

    /// Every existing test resolves its host somewhere harmless; without this they would all fail
    /// on "no canned DNS answer", which is the mock being loud rather than anything being wrong.
    fn public_dns() {
        mock::on_dns(
            "addons.example.org",
            vec![std::net::IpAddr::from([93, 184, 216, 34])],
        );
    }

    #[tokio::test]
    async fn a_name_that_resolves_to_a_private_address_is_refused_before_anything_connects() {
        // DNS rebinding: the name passes every check that looks at the name, and then points at
        // the router. Until 3.3 this was a documented hole; the answer is to resolve once, judge
        // what came back, and connect only to that.
        let _guard = mock::lock_and_reset();
        mock::on_dns(
            "addons.example.org",
            vec![std::net::IpAddr::from([192, 168, 1, 1])],
        );
        mock::on_prefix("https://addons.example.org", HttpResponse::ok(MANIFEST));

        let result = fetch_manifest::<MockEnv>("https://addons.example.org/b/").await;
        assert!(matches!(result, Err(AddonError::Refused(_))), "{result:?}");
        // And nothing was asked for: the refusal happens before the request, not after it.
        assert!(mock::state().requests.is_empty());
    }

    #[tokio::test]
    async fn one_private_address_among_public_ones_is_still_a_refusal() {
        // Answering with a good address and a bad one is the attack, not a coincidence: which one
        // gets used would be the client's choice rather than ours.
        let _guard = mock::lock_and_reset();
        mock::on_dns(
            "addons.example.org",
            vec![
                std::net::IpAddr::from([93, 184, 216, 34]),
                std::net::IpAddr::from([10, 0, 0, 5]),
            ],
        );
        mock::on_prefix("https://addons.example.org", HttpResponse::ok(MANIFEST));

        let result = fetch_manifest::<MockEnv>("https://addons.example.org/b/").await;
        assert!(matches!(result, Err(AddonError::Refused(_))), "{result:?}");
    }

    #[tokio::test]
    async fn being_sent_on_to_this_device_is_refused() {
        let _guard = mock::lock_and_reset();
        public_dns();
        mock::on_dns("rebound.example.org", vec!["::ffff:127.0.0.1".parse().unwrap()]);
        for to in ["http://127.0.0.1:4000/", "https://127.0.0.1/", "https://[::ffff:10.0.0.1]/", "https://rebound.example.org/", "file:///etc/passwd"] {
            let mut answer = HttpResponse::with_status(302, "");
            answer.headers.push(("Location".into(), to.into()));
            mock::on_url("https://addons.example.org/b/manifest.json", answer);
            let result = fetch_manifest::<MockEnv>("https://addons.example.org/b").await;
            assert!(matches!(result, Err(AddonError::Refused(_))), "{to}: {result:?}");
        }
        assert!(mock::state().requests.iter().all(|r| r.url.starts_with("https://addons.example.org/")));
        // And to somewhere public it is followed.
        let mut answer = HttpResponse::with_status(302, "");
        answer.headers.push(("Location".into(), "/moved.json".into()));
        mock::on_url("https://addons.example.org/b/manifest.json", answer);
        mock::on_url("https://addons.example.org/moved.json", HttpResponse::ok(MANIFEST));
        assert!(fetch_manifest::<MockEnv>("https://addons.example.org/b").await.is_ok());
    }

    #[tokio::test]
    async fn an_approved_address_is_pinned_onto_the_request() {
        // The other half: having judged an address, the connection has to go *there*, or a second
        // lookup could still send it somewhere else.
        let _guard = mock::lock_and_reset();
        public_dns();
        mock::on_prefix("https://addons.example.org", HttpResponse::ok(MANIFEST));

        let _ = fetch_manifest::<MockEnv>("https://addons.example.org/b/").await;
        let sent = mock::state().requests.first().cloned().expect("a request");
        assert_eq!(
            sent.pin_to,
            vec![std::net::SocketAddr::from(([93, 184, 216, 34], 443))]
        );
    }

    #[tokio::test]
    async fn a_host_that_does_not_resolve_is_unreachable_rather_than_unpinned() {
        // Falling back to an unpinned connection when the lookup says nothing would hand the
        // decision straight back to the resolver, which is what this whole path avoids.
        let _guard = mock::lock_and_reset();
        mock::on_dns("addons.example.org", vec![]);
        mock::on_prefix("https://addons.example.org", HttpResponse::ok(MANIFEST));

        let result = fetch_manifest::<MockEnv>("https://addons.example.org/b/").await;
        assert!(matches!(result, Err(AddonError::Unreachable(_))), "{result:?}");
        assert!(mock::state().requests.is_empty());
    }

    fn installed() -> InstalledAddon {
        InstalledAddon {
            manifest: Manifest::parse(MANIFEST.as_bytes()).unwrap(),
            base_url: "https://addons.example.org/b".into(),
            enabled: true,
        }
    }

    #[tokio::test]
    async fn installing_fetches_and_validates_the_manifest() {
        let _guard = mock::lock_and_reset();
        public_dns();
        mock::on_url(
            "https://addons.example.org/b/manifest.json",
            HttpResponse::ok(MANIFEST),
        );
        // The trailing slash must not produce a double slash in the manifest URL.
        let (manifest, base) = fetch_manifest::<MockEnv>("https://addons.example.org/b/")
            .await
            .unwrap();
        assert_eq!(manifest.id, "org.example.b");
        assert_eq!(base, "https://addons.example.org/b");
    }

    #[tokio::test]
    async fn a_private_address_is_refused_before_any_request_leaves() {
        let _guard = mock::lock_and_reset();
        assert!(fetch_manifest::<MockEnv>("https://169.254.169.254/")
            .await
            .is_err());
        // And nothing was even attempted -- the check is before the fetch, not after it.
        assert!(mock::state().requests.is_empty());
    }

    #[tokio::test]
    async fn a_resolved_url_is_validated_every_time_not_just_at_install() {
        let _guard = mock::lock_and_reset();
        public_dns();
        mock::on_prefix(
            "https://addons.example.org/b/stream",
            HttpResponse::ok(r#"{"url":"file:///data/data/com.varuna.rustify/x.db"}"#),
        );
        let result = resolve_stream::<MockEnv>(&installed(), &query()).await;
        assert!(matches!(result, Err(AddonError::Refused(_))));
    }

    #[tokio::test]
    async fn a_loopback_stream_url_is_refused() {
        let _guard = mock::lock_and_reset();
        public_dns();
        // Would aim the player at this device's own services, the local streaming server included.
        mock::on_prefix(
            "https://addons.example.org/b/stream",
            HttpResponse::ok(r#"{"url":"http://127.0.0.1:9/steal"}"#),
        );
        assert!(resolve_stream::<MockEnv>(&installed(), &query())
            .await
            .is_err());
    }

    #[tokio::test]
    async fn a_good_answer_comes_back_whole() {
        let _guard = mock::lock_and_reset();
        public_dns();
        mock::on_prefix(
            "https://addons.example.org/b/stream",
            HttpResponse::ok(
                r#"{"url":"https://cdn.example.org/a.m4a","mime":"audio/mp4","expiresAtMs":123}"#,
            ),
        );
        let answer = resolve_stream::<MockEnv>(&installed(), &query())
            .await
            .unwrap()
            .unwrap();
        assert_eq!(answer.url, "https://cdn.example.org/a.m4a");
        assert_eq!(answer.mime.as_deref(), Some("audio/mp4"));
        assert_eq!(answer.expires_at_ms, Some(123));
    }

    #[tokio::test]
    async fn not_having_the_track_is_not_an_error() {
        let _guard = mock::lock_and_reset();
        public_dns();
        mock::on_prefix(
            "https://addons.example.org/b/stream",
            HttpResponse::with_status(404, ""),
        );
        assert_eq!(
            resolve_stream::<MockEnv>(&installed(), &query())
                .await
                .unwrap(),
            None
        );
    }

    #[tokio::test]
    async fn a_local_track_is_never_sent_to_a_third_party() {
        let _guard = mock::lock_and_reset();
        public_dns();
        let local = TrackQuery {
            kind: "local".into(),
            id: "content://media/external/audio/media/1234".into(),
            ..query()
        };
        assert!(!local.is_sendable());
        assert_eq!(
            resolve_stream::<MockEnv>(&installed(), &local)
                .await
                .unwrap(),
            None
        );
        // The point: the request never happened. Someone's storage layout is not addon business.
        assert!(mock::state().requests.is_empty());
    }

    #[test]
    fn the_query_string_carries_metadata_and_nothing_else() {
        let encoded = query().to_query_string();
        assert!(encoded.contains("kind=spotify"));
        assert!(encoded.contains("isrc=USUM71700966"));
        assert!(encoded.contains("duration_ms=210000"));
        assert!(encoded.contains("artist=An%20artist"));
        // The whole privacy claim, as an assertion rather than a promise in a comment.
        for forbidden in ["token", "sp_dc", "cookie", "Bearer", "user"] {
            assert!(
                !encoded.contains(forbidden),
                "query string leaked {forbidden}: {encoded}"
            );
        }
    }
}

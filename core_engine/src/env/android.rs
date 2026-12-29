// core_engine/src/env/android.rs
//
// The Android implementation of [`Env`]. This is the only file in the engine that is allowed to
// assume Android; everything above it is portable by construction.

use super::{
    ByteStream, Env, EnvError, HttpRequest, HttpResponse, HttpResponseHead, LogLevel, Method,
    TryEnvFuture,
};

use std::path::PathBuf;
use std::sync::OnceLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::io::AsyncWriteExt;

/// Where persisted keys live. Set from JNI at startup; falls back to the resolver cache directory,
/// which the app already initialises, so there is one less thing to forget to wire up.
static STORAGE_DIR: OnceLock<PathBuf> = OnceLock::new();

/// One client for the whole process: connection pooling and TLS session reuse are most of the
/// latency budget on mobile.
static HTTP: OnceLock<reqwest::Client> = OnceLock::new();

/// Sets the directory persisted keys are written to. Idempotent; the first call wins.
pub fn init_storage_dir(dir: &str) {
    let _ = STORAGE_DIR.set(PathBuf::from(dir));
}

/// Ceiling for any request that does not set its own [`HttpRequest::timeout_ms`].
///
/// This is a safety net with teeth, not a default anyone should rely on. Before 3.0 the Spotify
/// client owned its own `reqwest::Client` with a 15 s whole-request timeout; when requests moved
/// behind `Env` that timeout moved to `SpotifyClient::base_request`, which left every *other*
/// caller — the GQL hash scraper pulling a 4.7 MB bundle, the streaming server fetching upstream —
/// with a connect timeout and **nothing bounding the read**. On a slow connection that is a request
/// that never returns, which is precisely the failure this app already has a name for (point N).
const DEFAULT_REQUEST_TIMEOUT: Duration = Duration::from_secs(30);

/// Ceiling for a whole download in [`Env::fetch_to_file`]. Ten minutes is not a latency budget, it
/// is a "this will never finish" detector: a FLAC on a bad connection can genuinely take minutes,
/// and the 30 s request ceiling would kill every one of them.
const DOWNLOAD_TIMEOUT_MS: u64 = 10 * 60 * 1000;

/// A second client, for [`Env::fetch_stream`] only.
///
/// It exists because of one setting: [`HTTP`] carries a whole-request timeout, which is right for a
/// request and wrong for a stream. A proxied track is a single HTTP response that stays open for the
/// length of the song, so a thirty-second ceiling on it is a timer that cuts playback off in the
/// middle of the third minute — and it would look like a network problem rather than like ours.
///
/// The connect timeout stays: failing to reach the CDN at all still has to give up.
static STREAMING_HTTP: OnceLock<reqwest::Client> = OnceLock::new();

fn streaming_client() -> &'static reqwest::Client {
    STREAMING_HTTP.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .pool_idle_timeout(Duration::from_secs(30))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn http_client() -> &'static reqwest::Client {
    HTTP.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .timeout(DEFAULT_REQUEST_TIMEOUT)
            .pool_idle_timeout(Duration::from_secs(30))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}


/// Clients that connect to one host at one pinned set of addresses.
///
/// Keyed by host plus the addresses, so a name that legitimately moves gets a new client rather than
/// a stale one. `reqwest` can only pin at build time, hence a client per pinned host — add-ons are
/// few, and a handful of pooled clients is a trade worth making to close DNS rebinding.
static PINNED_HTTP: OnceLock<std::sync::Mutex<std::collections::HashMap<String, reqwest::Client>>> =
    OnceLock::new();

fn pinned_client(host: &str, addrs: &[std::net::SocketAddr]) -> reqwest::Client {
    let key = {
        let mut key = String::from(host);
        for addr in addrs {
            key.push('|');
            key.push_str(&addr.to_string());
        }
        key
    };
    let map = PINNED_HTTP.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()));
    if let Ok(map) = map.lock() {
        if let Some(client) = map.get(&key) {
            return client.clone();
        }
    }

    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(10))
        .timeout(DEFAULT_REQUEST_TIMEOUT)
        .pool_idle_timeout(Duration::from_secs(30))
        .resolve_to_addrs(host, addrs)
        // Whoever pins has judged one address. Following would connect to another that nobody has: this
        // device's own, for one. `addon::transport::careful` follows, judging each.
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .unwrap_or_else(|_| reqwest::Client::new());

    if let Ok(mut map) = map.lock() {
        // Bounded: an add-on list is short, and this is not a general-purpose cache. Clearing
        // wholesale beats an eviction policy for something that should never reach ten entries.
        if map.len() > 32 {
            map.clear();
        }
        map.insert(key, client.clone());
    }
    client
}

/// The client for a request: the shared one, or a pinned one when the caller approved addresses.
fn client_for(req: &HttpRequest) -> reqwest::Client {
    if req.pin_to.is_empty() {
        return http_client().clone();
    }
    match reqwest::Url::parse(&req.url)
        .ok()
        .and_then(|url| url.host_str().map(str::to_owned))
    {
        Some(host) => pinned_client(&host, &req.pin_to),
        // A URL with no host cannot be pinned and cannot be fetched either; let the normal client
        // produce the normal error rather than inventing one here.
        None => http_client().clone(),
    }
}

/// Keys live in their own subdirectory so they cannot collide with the loose JSON files the engine
/// wrote before this abstraction existed (`youtube_mappings.json` and friends).
fn storage_path(key: &str) -> Option<PathBuf> {
    let base = match STORAGE_DIR.get() {
        Some(dir) => dir.clone(),
        None => PathBuf::from(crate::youtube::server::get_cache_dir()?),
    };
    Some(base.join("store").join(super::storage::sanitise_key(key)))
}

fn to_reqwest_method(method: Method) -> reqwest::Method {
    match method {
        Method::Get => reqwest::Method::GET,
        Method::Post => reqwest::Method::POST,
        Method::Put => reqwest::Method::PUT,
        Method::Delete => reqwest::Method::DELETE,
        Method::Head => reqwest::Method::HEAD,
        Method::Propfind => reqwest::Method::from_bytes(b"PROPFIND").unwrap_or_default(),
    }
}

pub struct AndroidEnv;

impl Env for AndroidEnv {
    fn fetch(req: HttpRequest) -> TryEnvFuture<HttpResponse> {
        Box::pin(async move {
            let mut builder = client_for(&req).request(to_reqwest_method(req.method), &req.url);
            for (name, value) in &req.headers {
                builder = builder.header(name.as_str(), value.as_str());
            }
            if let Some(ms) = req.timeout_ms {
                builder = builder.timeout(Duration::from_millis(ms));
            }
            if let Some(body) = req.body {
                builder = builder.body(body);
            }

            let response = builder
                .send()
                .await
                .map_err(|e| EnvError::Fetch(e.to_string()))?;

            let status = response.status().as_u16();
            // Collected before `bytes()`, which consumes the response.
            let headers = response
                .headers()
                .iter()
                .filter_map(|(name, value)| {
                    value
                        .to_str()
                        .ok()
                        .map(|value| (name.as_str().to_string(), value.to_string()))
                })
                .collect();
            let body = response
                .bytes()
                .await
                .map_err(|e| EnvError::Fetch(e.to_string()))?
                .to_vec();

            Ok(HttpResponse {
                status,
                headers,
                body,
            })
        })
    }

    fn fetch_to_file(req: HttpRequest, path: &str) -> TryEnvFuture<u64> {
        let path = PathBuf::from(path);
        Box::pin(async move {
            let mut builder = client_for(&req).request(to_reqwest_method(req.method), &req.url);
            for (name, value) in &req.headers {
                builder = builder.header(name.as_str(), value.as_str());
            }
            // A download is not a request: a 40 MB track over a slow connection legitimately takes
            // longer than `DEFAULT_REQUEST_TIMEOUT`, which is why this one is stated per call and
            // is generous. It is still bounded — an unbounded read is what point N is about.
            builder = builder.timeout(Duration::from_millis(
                req.timeout_ms.unwrap_or(DOWNLOAD_TIMEOUT_MS),
            ));
            if let Some(body) = req.body {
                builder = builder.body(body);
            }

            let mut response = builder
                .send()
                .await
                .map_err(|e| EnvError::Fetch(e.to_string()))?;
            let status = response.status().as_u16();
            if !(200..300).contains(&status) {
                return Err(EnvError::Fetch(format!("upstream answered {status}")));
            }

            if let Some(parent) = path.parent() {
                tokio::fs::create_dir_all(parent)
                    .await
                    .map_err(|e| EnvError::Storage(e.to_string()))?;
            }
            // Same reasoning as `set_storage`: write beside the destination and rename, so a
            // reader never sees a partial file under the name that means "complete".
            let mut tmp = path.clone().into_os_string();
            tmp.push(".part");
            let tmp = PathBuf::from(tmp);

            let mut written: u64 = 0;
            {
                let file = tokio::fs::File::create(&tmp)
                    .await
                    .map_err(|e| EnvError::Storage(e.to_string()))?;
                let mut file = tokio::io::BufWriter::new(file);
                // `chunk()` rather than `bytes()`: this is the whole point of the method. It needs
                // no `stream` feature and never materialises the body.
                loop {
                    let chunk = match response.chunk().await {
                        Ok(Some(chunk)) => chunk,
                        Ok(None) => break,
                        Err(e) => {
                            // The temporary is removed rather than left behind: it is indistinguishable
                            // from a complete download except by size, and nothing knows the size.
                            let _ = tokio::fs::remove_file(&tmp).await;
                            return Err(EnvError::Fetch(e.to_string()));
                        }
                    };
                    written += chunk.len() as u64;
                    if let Err(e) = file.write_all(&chunk).await {
                        let _ = tokio::fs::remove_file(&tmp).await;
                        return Err(EnvError::Storage(e.to_string()));
                    }
                }
                if let Err(e) = file.flush().await {
                    let _ = tokio::fs::remove_file(&tmp).await;
                    return Err(EnvError::Storage(e.to_string()));
                }
            }

            tokio::fs::rename(&tmp, &path)
                .await
                .map_err(|e| EnvError::Storage(e.to_string()))?;
            Ok(written)
        })
    }


    fn fetch_stream(req: HttpRequest) -> TryEnvFuture<(HttpResponseHead, ByteStream)> {
        Box::pin(async move {
            // Deliberately built without `http_client()`: that client carries a 30 s whole-request
            // timeout, and a whole-request timeout on a stream is a timer that cuts the song off in
            // the middle. This one bounds the connection and nothing else.
            // A pinned one stays pinned: it is a short answer read with a limit, never a song.
            let pinned = !req.pin_to.is_empty();
            let client = if pinned { client_for(&req) } else { streaming_client().clone() };
            let mut builder = client.request(to_reqwest_method(req.method), &req.url);
            for (name, value) in &req.headers {
                builder = builder.header(name.as_str(), value.as_str());
            }
            if let Some(ms) = req.timeout_ms.filter(|_| pinned) {
                builder = builder.timeout(Duration::from_millis(ms));
            }
            if let Some(body) = req.body {
                builder = builder.body(body);
            }

            let response = builder
                .send()
                .await
                .map_err(|e| EnvError::Fetch(e.to_string()))?;

            let head = HttpResponseHead {
                status: response.status().as_u16(),
                headers: response
                    .headers()
                    .iter()
                    .filter_map(|(name, value)| {
                        value
                            .to_str()
                            .ok()
                            .map(|value| (name.as_str().to_string(), value.to_string()))
                    })
                    .collect(),
            };

            // The body is pumped by its own task, feeding a bounded channel. That is what gives
            // backpressure for free: when the player stops reading, `send` parks and the task stops
            // pulling from the CDN — a paused track is not still downloading. And when the reader
            // goes away, `send` fails, the task ends and the connection closes.
            let (tx, stream) = ByteStream::channel();
            crate::get_runtime().spawn(async move {
                let mut response = response;
                loop {
                    let chunk = match response.chunk().await {
                        Ok(Some(chunk)) => Ok(chunk),
                        Ok(None) => break,
                        Err(e) => Err(EnvError::Fetch(e.to_string())),
                    };
                    let failed = chunk.is_err();
                    if tx.send(chunk).await.is_err() || failed {
                        break;
                    }
                }
            });

            Ok((head, stream))
        })
    }

    fn resolve_host(host: &str, port: u16) -> TryEnvFuture<Vec<std::net::SocketAddr>> {
        let target = format!("{host}:{port}");
        Box::pin(async move {
            // `lookup_host` runs the platform resolver on a blocking pool, which is exactly what is
            // wanted: the same answer the connection would have got, one step earlier, where it can
            // still be refused.
            let addrs = tokio::net::lookup_host(target.as_str())
                .await
                .map_err(|e| EnvError::Fetch(format!("could not resolve {target}: {e}")))?;
            Ok(addrs.collect())
        })
    }
    fn get_storage(key: &str) -> TryEnvFuture<Option<String>> {
        let path = storage_path(key);
        Box::pin(async move {
            let path = path.ok_or_else(|| EnvError::Storage("storage dir not initialised".into()))?;
            match tokio::fs::read_to_string(&path).await {
                Ok(contents) => Ok(Some(contents)),
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
                Err(e) => Err(EnvError::Storage(e.to_string())),
            }
        })
    }

    fn set_storage(key: &str, value: Option<&str>) -> TryEnvFuture<()> {
        let path = storage_path(key);
        let value = value.map(str::to_owned);
        Box::pin(async move {
            let path = path.ok_or_else(|| EnvError::Storage("storage dir not initialised".into()))?;
            let value = match value {
                Some(value) => value,
                // Deleting what is not there is a success, not a failure.
                None => {
                    return match tokio::fs::remove_file(&path).await {
                        Ok(()) => Ok(()),
                        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
                        Err(e) => Err(EnvError::Storage(e.to_string())),
                    }
                }
            };

            if let Some(parent) = path.parent() {
                tokio::fs::create_dir_all(parent)
                    .await
                    .map_err(|e| EnvError::Storage(e.to_string()))?;
            }

            // Write to a temporary file and rename over the target. `rename` is atomic within a
            // filesystem, so a process death mid-write leaves the previous value intact instead of
            // a half-written file — which is how a truncated JSON becomes a wiped library.
            //
            // Appended, not `with_extension("tmp")`: that *replaces* the extension, so the keys
            // `schema.v1` and `schema.v2` would share one temporary and race each other.
            let tmp = {
                let mut tmp = path.clone().into_os_string();
                tmp.push(".tmp");
                PathBuf::from(tmp)
            };
            tokio::fs::write(&tmp, value.as_bytes())
                .await
                .map_err(|e| EnvError::Storage(e.to_string()))?;
            tokio::fs::rename(&tmp, &path)
                .await
                .map_err(|e| EnvError::Storage(e.to_string()))?;
            Ok(())
        })
    }

    fn append_storage(key: &str, text: &str) -> TryEnvFuture<()> {
        let path = storage_path(key);
        let text = text.to_owned();
        Box::pin(async move {
            use tokio::io::AsyncWriteExt;
            let path = path.ok_or_else(|| EnvError::Storage("storage dir not initialised".into()))?;
            if let Some(parent) = path.parent() {
                tokio::fs::create_dir_all(parent)
                    .await
                    .map_err(|e| EnvError::Storage(e.to_string()))?;
            }
            let mut file = tokio::fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(&path)
                .await
                .map_err(|e| EnvError::Storage(e.to_string()))?;
            // One write of whole lines: a process death can at worst lose the tail of this line,
            // which the reader skips, never a line already there.
            file.write_all(text.as_bytes())
                .await
                .map_err(|e| EnvError::Storage(e.to_string()))?;
            file.sync_data()
                .await
                .map_err(|e| EnvError::Storage(e.to_string()))?;
            Ok(())
        })
    }

    fn now_ms() -> i64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0)
    }

    fn exec_concurrent<F>(future: F)
    where
        F: std::future::Future<Output = ()> + Send + 'static,
    {
        // Explicitly the engine's runtime rather than `tokio::spawn`, which panics when called from
        // a thread with no runtime in scope — and JNI calls arrive on JVM threads.
        crate::get_runtime().spawn(future);
    }

    fn log(level: LogLevel, tag: &str, message: &str) {
        #[cfg(target_os = "android")]
        {
            use std::ffi::CString;
            extern "C" {
                fn __android_log_write(
                    prio: std::os::raw::c_int,
                    tag: *const std::os::raw::c_char,
                    text: *const std::os::raw::c_char,
                ) -> std::os::raw::c_int;
            }
            let prio = match level {
                LogLevel::Debug => 3,
                LogLevel::Info => 4,
                LogLevel::Warn => 5,
                LogLevel::Error => 6,
            };
            if let (Ok(tag), Ok(text)) = (CString::new(tag), CString::new(message)) {
                unsafe {
                    __android_log_write(prio, tag.as_ptr(), text.as_ptr());
                }
            }
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = level;
            eprintln!("[{tag}] {message}");
        }
    }
}

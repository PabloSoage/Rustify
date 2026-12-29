// core_engine/src/proxy.rs
//
// The way out: straight to the network, or through the proxy chosen in Settings (issue #15). One place decides it for
// everything the core asks: requests and streams (`env::android`), rustypipe's own client, and the two long-lived
// connections that are not HTTP, the brokers' (`jam::session`) and the friends' relays, which `dial`.
//
// What is on this device or in the house goes straight: a server of one's own, a speaker, the core's own server. Names
// are asked of the proxy and not of the system, so a network that lies about them, or that keeps a list, does not know.
// Nothing falls back to going straight: with a proxy that does not answer, nothing is reached.

use std::net::IpAddr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, RwLock};

use base64::Engine;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpStream;
use url::{Host, Url};

static CHOSEN: RwLock<Option<Arc<Url>>> = RwLock::new(None);
/// Moves with every change: a client made for another way is not used again.
static TURN: AtomicU64 = AtomicU64::new(0);

/// `socks5://user:password@host:port`, `http://…` or `https://…`; empty for none.
pub fn choose(address: &str) -> Result<(), String> {
    let next = if address.trim().is_empty() { None } else { Some(Arc::new(read(address)?)) };
    let mut chosen = CHOSEN.write().unwrap_or_else(|e| e.into_inner());
    if *chosen != next {
        *chosen = next;
        TURN.fetch_add(1, Ordering::SeqCst);
    }
    Ok(())
}

fn read(address: &str) -> Result<Url, String> {
    // `socks5h` is what reqwest and curl call asking the proxy for the names, the only way here.
    let address = address.trim();
    let address = ["socks5://", "socks://"].iter().find_map(|s| address.strip_prefix(s)).map_or(address.to_string(), |rest| format!("socks5h://{rest}"));
    let url = Url::parse(&address).map_err(|e| e.to_string())?;
    if !matches!(url.scheme(), "socks5h" | "http" | "https") {
        return Err(format!("not a kind of proxy: {}", url.scheme()));
    }
    if url.host_str().is_none_or(str::is_empty) || (url.scheme() == "socks5h" && url.port().is_none()) {
        return Err("a proxy needs a host and a port".into());
    }
    Ok(url)
}

pub fn chosen() -> Option<Arc<Url>> {
    CHOSEN.read().unwrap_or_else(|e| e.into_inner()).clone()
}

/// Which choice is in force; a client is kept with the number it was made under.
pub fn turn() -> u64 {
    TURN.load(Ordering::SeqCst)
}

/// A client that goes the chosen way. With none chosen it is left as it was, reading the environment's variables.
pub fn through(builder: reqwest::ClientBuilder) -> reqwest::ClientBuilder {
    match chosen() {
        None => builder,
        Some(proxy) => builder.proxy(reqwest::Proxy::custom(move |url| (!at_home(url.host())).then(|| (*proxy).clone()))),
    }
}

/// One client for the process, made again when the way changes.
pub struct Kept(RwLock<Option<(u64, reqwest::Client)>>);

impl Kept {
    pub const fn new() -> Self {
        Self(RwLock::new(None))
    }

    pub fn get(&self, builder: impl Fn() -> reqwest::ClientBuilder) -> reqwest::Client {
        let turn = turn();
        if let Some((at, client)) = &*self.0.read().unwrap_or_else(|e| e.into_inner()) {
            if *at == turn {
                return client.clone();
            }
        }
        // Never a plain client in its place: it would go straight out.
        let client = through(builder()).build().expect("the TLS roots are built in");
        *self.0.write().unwrap_or_else(|e| e.into_inner()) = Some((turn, client.clone()));
        client
    }
}

impl Default for Kept {
    fn default() -> Self {
        Self::new()
    }
}

/// Whether it is this device or one of the house's, which no proxy leads to.
pub fn at_home(host: Option<Host<&str>>) -> bool {
    match host {
        Some(Host::Domain(name)) => {
            let name = name.trim_end_matches('.').to_ascii_lowercase();
            !name.contains('.') || [".localhost", ".local", ".lan", ".home.arpa"].iter().any(|end| name.ends_with(end))
        }
        Some(Host::Ipv4(ip)) => private(IpAddr::V4(ip)),
        Some(Host::Ipv6(ip)) => private(IpAddr::V6(ip)),
        None => true,
    }
}

fn private(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(ip) => ip.is_loopback() || ip.is_private() || ip.is_link_local() || ip.is_unspecified(),
        IpAddr::V6(ip) => ip.is_loopback() || ip.is_unspecified() || (ip.segments()[0] & 0xfe00) == 0xfc00 || (ip.segments()[0] & 0xffc0) == 0xfe80,
    }
}

pub trait Wire: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Wire for T {}

/// A connection to [host] for what is not HTTP, the chosen way.
pub async fn dial(host: &str, port: u16) -> std::io::Result<Box<dyn Wire>> {
    let host = host.trim_matches(['[', ']']);
    let parsed = host.parse::<IpAddr>();
    let near = match parsed {
        Ok(ip) => private(ip),
        Err(_) => at_home(Some(Host::Domain(host))),
    };
    let Some(proxy) = chosen().filter(|_| !near) else {
        return Ok(Box::new(connect(host, port).await?));
    };
    let at = proxy.host_str().unwrap_or_default().trim_matches(['[', ']']).to_string();
    let tcp = connect(&at, proxy.port_or_known_default().unwrap_or(1080)).await?;
    let mut wire: Box<dyn Wire> = if proxy.scheme() == "https" {
        let name = rustls::pki_types::ServerName::try_from(at).map_err(std::io::Error::other)?;
        Box::new(tokio_rustls::TlsConnector::from(Arc::new(crate::jam::session::tls_config())).connect(name, tcp).await?)
    } else {
        Box::new(tcp)
    };
    let who = (!proxy.username().is_empty()).then(|| (plain(proxy.username()), plain(proxy.password().unwrap_or_default())));
    if proxy.scheme() == "socks5h" { socks(&mut wire, host, port, who).await? } else { tunnel(&mut wire, host, port, who).await? }
    Ok(wire)
}

async fn connect(host: &str, port: u16) -> std::io::Result<TcpStream> {
    let tcp = TcpStream::connect((host, port)).await?;
    let _ = tcp.set_nodelay(true);
    Ok(tcp)
}

fn plain(text: &str) -> String {
    percent_encoding::percent_decode_str(text).decode_utf8_lossy().into_owned()
}

fn refused(why: impl Into<String>) -> std::io::Error {
    std::io::Error::other(format!("the proxy: {}", why.into()))
}

/// RFC 1928, and 1929 for the name and password.
async fn socks(wire: &mut Box<dyn Wire>, host: &str, port: u16, who: Option<(String, String)>) -> std::io::Result<()> {
    wire.write_all(if who.is_some() { &[5, 2, 0, 2] } else { &[5, 1, 0] }).await?;
    let mut two = [0u8; 2];
    wire.read_exact(&mut two).await?;
    match (two, who) {
        ([5, 0], _) => {}
        ([5, 2], Some((user, password))) => {
            let mut ask = vec![1];
            for part in [&user, &password] {
                ask.push(u8::try_from(part.len()).map_err(|_| refused("the name or the password is too long"))?);
                ask.extend_from_slice(part.as_bytes());
            }
            wire.write_all(&ask).await?;
            wire.read_exact(&mut two).await?;
            if two[1] != 0 {
                return Err(refused("wrong name or password"));
            }
        }
        ([5, _], _) => return Err(refused("it asks for a name and a password")),
        _ => return Err(refused("not SOCKS5")),
    }
    let mut ask = vec![5, 1, 0];
    match host.parse::<IpAddr>() {
        Ok(IpAddr::V4(ip)) => { ask.push(1); ask.extend(ip.octets()) }
        Ok(IpAddr::V6(ip)) => { ask.push(4); ask.extend(ip.octets()) }
        Err(_) => {
            ask.extend([3, u8::try_from(host.len()).map_err(|_| refused("the address is too long"))?]);
            ask.extend_from_slice(host.as_bytes());
        }
    }
    ask.extend(port.to_be_bytes());
    wire.write_all(&ask).await?;
    let mut head = [0u8; 4];
    wire.read_exact(&mut head).await?;
    if head[1] != 0 {
        return Err(refused(format!("could not reach {host} ({})", head[1])));
    }
    let rest = match head[3] {
        1 => 4,
        4 => 16,
        _ => wire.read_u8().await? as usize,
    };
    wire.read_exact(&mut vec![0; rest + 2]).await?;
    Ok(())
}

async fn tunnel(wire: &mut Box<dyn Wire>, host: &str, port: u16, who: Option<(String, String)>) -> std::io::Result<()> {
    let to = if host.contains(':') { format!("[{host}]:{port}") } else { format!("{host}:{port}") };
    let mut ask = format!("CONNECT {to} HTTP/1.1\r\nHost: {to}\r\n");
    if let Some((user, password)) = who {
        ask += &format!("Proxy-Authorization: Basic {}\r\n", base64::engine::general_purpose::STANDARD.encode(format!("{user}:{password}")));
    }
    wire.write_all((ask + "\r\n").as_bytes()).await?;
    // A byte at a time: what follows the head is the other end's already.
    let mut head = Vec::new();
    while !head.ends_with(b"\r\n\r\n") {
        if head.len() > 8 * 1024 {
            return Err(refused("not HTTP"));
        }
        head.push(wire.read_u8().await?);
    }
    let first = String::from_utf8_lossy(&head).lines().next().unwrap_or_default().to_string();
    match first.split(' ').nth(1) {
        Some("200") => Ok(()),
        Some("407") => Err(refused("wrong name or password")),
        _ => Err(refused(first)),
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use tokio::net::TcpListener;

    /// The choice is the process's: one test at a time.
    static ONE: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

    /// A SOCKS5 server that wants "me" and "p@ss" and sends every name to [to], saying which it was asked for.
    async fn a_proxy(to: std::net::SocketAddr) -> (u16, tokio::sync::mpsc::UnboundedReceiver<String>) {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let (tell, told) = tokio::sync::mpsc::unbounded_channel();
        tokio::spawn(async move {
            while let Ok((mut s, _)) = listener.accept().await {
                let tell = tell.clone();
                tokio::spawn(async move {
                    let n = { s.read_u8().await?; s.read_u8().await? };
                    s.read_exact(&mut vec![0; n as usize]).await?;
                    s.write_all(&[5, 2]).await?;
                    s.read_u8().await?;
                    let mut said = Vec::new();
                    for _ in 0..2 {
                        let mut part = vec![0; s.read_u8().await? as usize];
                        s.read_exact(&mut part).await?;
                        said.push(String::from_utf8_lossy(&part).into_owned());
                    }
                    let right = said == ["me", "p@ss"];
                    s.write_all(&[1, !right as u8]).await?;
                    if !right { return Ok(()); }
                    let mut head = [0; 4];
                    s.read_exact(&mut head).await?;
                    assert_eq!(head[3], 3, "the name goes to the proxy, not what the system says it is");
                    let mut name = vec![0; s.read_u8().await? as usize];
                    s.read_exact(&mut name).await?;
                    let port = s.read_u16().await?;
                    let _ = tell.send(format!("{}:{port}", String::from_utf8_lossy(&name)));
                    s.write_all(&[5, 0, 0, 1, 0, 0, 0, 0, 0, 0]).await?;
                    tokio::io::copy_bidirectional(&mut s, &mut TcpStream::connect(to).await?).await?;
                    std::io::Result::Ok(())
                });
            }
        });
        (port, told)
    }

    async fn a_page() -> std::net::SocketAddr {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let at = listener.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((mut s, _)) = listener.accept().await {
                tokio::spawn(async move {
                    let _ = s.read(&mut [0; 2048]).await;
                    let _ = s.write_all(b"HTTP/1.1 200 OK\r\ncontent-length: 5\r\nconnection: close\r\n\r\nhello").await;
                });
            }
        });
        at
    }

    #[tokio::test]
    async fn requests_and_connections_go_through_it_by_name() {
        let _one = ONE.lock().await;
        let page = a_page().await;
        let (port, mut told) = a_proxy(page).await;
        choose(&format!("socks5://me:p%40ss@127.0.0.1:{port}")).unwrap();

        let kept = Kept::new();
        let text = kept.get(reqwest::Client::builder).get("http://song.invalid/a").send().await.unwrap().text().await.unwrap();
        assert_eq!((text.as_str(), told.recv().await.unwrap().as_str()), ("hello", "song.invalid:80"));

        let mut wire = dial("relay.invalid", 1234).await.unwrap();
        wire.write_all(b"GET / HTTP/1.1\r\n\r\n").await.unwrap();
        let mut heard = String::new();
        wire.read_to_string(&mut heard).await.unwrap();
        assert!(heard.ends_with("hello"));
        assert_eq!(told.recv().await.unwrap(), "relay.invalid:1234");

        // The house, straight.
        assert_eq!(kept.get(reqwest::Client::builder).get(format!("http://{page}/")).send().await.unwrap().text().await.unwrap(), "hello");
        assert!(told.try_recv().is_err());

        // A wrong password reaches nothing, by either way.
        choose(&format!("socks5://me:other@127.0.0.1:{port}")).unwrap();
        assert!(kept.get(reqwest::Client::builder).get("http://song.invalid/a").send().await.is_err());
        assert!(dial("relay.invalid", 1234).await.err().unwrap().to_string().contains("wrong name or password"));
        choose("").unwrap();
    }

    #[tokio::test]
    async fn an_http_proxy_opens_a_tunnel() {
        let _one = ONE.lock().await;
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let asked = tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut head = Vec::new();
            while !head.ends_with(b"\r\n\r\n") { head.push(s.read_u8().await.unwrap()); }
            s.write_all(b"HTTP/1.1 200 Connection established\r\n\r\nafter").await.unwrap();
            String::from_utf8(head).unwrap()
        });
        choose(&format!("http://me:secret@127.0.0.1:{port}")).unwrap();
        let mut wire = dial("relay.invalid", 443).await.unwrap();
        choose("").unwrap();
        let mut heard = String::new();
        wire.read_to_string(&mut heard).await.unwrap();
        assert_eq!(heard, "after");
        let asked = asked.await.unwrap();
        assert!(asked.starts_with("CONNECT relay.invalid:443 HTTP/1.1\r\n") && asked.contains("Basic bWU6c2VjcmV0"), "{asked}");
    }

    #[test]
    fn what_is_and_is_not_a_proxy() {
        assert_eq!(read(" socks5://127.0.0.1:1080 ").unwrap().as_str(), "socks5h://127.0.0.1:1080");
        assert!(read("http://proxy.example").is_ok() && read("https://me:x@proxy.example:8443").is_ok());
        for bad in ["proxy.example:1080", "socks4://a:1", "socks5://a", "ftp://a:1", "socks5://:1080"] {
            assert!(read(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn what_is_at_home() {
        let home = |url: &str| at_home(Url::parse(url).unwrap().host());
        for near in ["http://localhost:1", "http://nas/", "http://music.local", "http://192.168.1.4", "http://10.0.0.2", "http://[::1]:3", "http://[fd00::1]", "http://127.0.0.1"] {
            assert!(home(near), "{near}");
        }
        for far in ["https://open.spotify.com", "http://8.8.8.8", "http://[2606:4700::1111]", "http://local.example"] {
            assert!(!home(far), "{far}");
        }
    }
}

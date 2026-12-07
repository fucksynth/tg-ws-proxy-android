//! Обход DPI для подключений к Cloudflare (Worker'ы и CF-прокси домены).
//!
//! Без root на Android нельзя слать «фейковые» пакеты с низким TTL, поэтому
//! используются приёмы, которые работают из обычного сокета:
//!   * дробление ClientHello на несколько TCP-сегментов (в т.ч. посреди SNI);
//!   * дробление ClientHello на несколько TLS-записей (DPI, собирающий только
//!     первую запись, не видит SNI целиком);
//!   * смешанный регистр SNI;
//!   * альтернативные порты Cloudflare (8443, 2053, 2083, 2087, 2096 / 8080, 8880);
//!   * подключение к «чистым» IP Cloudflare в обход DNS и заблокированных подсетей;
//!   * plain HTTP с разрезанным заголовком Host.
//!
//! В режиме «Авто» способы перебираются (несколько параллельно), рабочий
//! запоминается для домена и сохраняется на диск. Когда он перестаёт работать,
//! перебор запускается заново.

use crate::config::*;
use crate::ws::{ws_connect_custom, ConnectOpts, RawWebSocket, WsError};
use crate::{ldebug, linfo, lwarn, tr};
use once_cell::sync::Lazy;
use parking_lot::RwLock;
use std::collections::HashMap;
use std::future::Future;
use std::io;
use std::pin::Pin;
use std::sync::atomic::{AtomicI32, AtomicU64, Ordering};
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::{Duration, Instant};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
use tokio::net::TcpStream;
pub use crate::desync::*;

// ---------------------------------------------------------------------------
// DpiStream — TcpStream, режущий первую исходящую порцию
// ---------------------------------------------------------------------------

pub struct DpiStream {
    inner: TcpStream,
    desync: Option<Desync>,
    pending: std::collections::VecDeque<Vec<u8>>,
    off: usize,
    delay: Duration,
    sleep: Option<Pin<Box<tokio::time::Sleep>>>,
}

impl DpiStream {
    pub fn new(inner: TcpStream, desync: Desync) -> Self {
        DpiStream {
            inner,
            delay: Duration::from_millis(desync.delay_ms),
            desync: if desync.is_none() { None } else { Some(desync) },
            pending: Default::default(),
            off: 0,
            sleep: None,
        }
    }

    pub fn tcp(&self) -> &TcpStream {
        &self.inner
    }

    fn drain(&mut self, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        loop {
            if let Some(s) = self.sleep.as_mut() {
                match s.as_mut().poll(cx) {
                    Poll::Ready(()) => self.sleep = None,
                    Poll::Pending => return Poll::Pending,
                }
            }
            let Some(front) = self.pending.front() else {
                return Poll::Ready(Ok(()));
            };
            let n = match Pin::new(&mut self.inner).poll_write(cx, &front[self.off..]) {
                Poll::Ready(Ok(n)) => n,
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Pending => return Poll::Pending,
            };
            if n == 0 {
                return Poll::Ready(Err(io::ErrorKind::WriteZero.into()));
            }
            self.off += n;
            if self.off >= front.len() {
                self.pending.pop_front();
                self.off = 0;
                if !self.pending.is_empty() && !self.delay.is_zero() {
                    self.sleep = Some(Box::pin(tokio::time::sleep(self.delay)));
                }
            }
        }
    }
}

impl AsyncRead for DpiStream {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        // Досылаем хвост, если writer не дождался.
        if !self.pending.is_empty() {
            if let Poll::Ready(Err(e)) = self.drain(cx) {
                return Poll::Ready(Err(e));
            }
        }
        Pin::new(&mut self.inner).poll_read(cx, buf)
    }
}

impl AsyncWrite for DpiStream {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        match self.drain(cx) {
            Poll::Ready(Ok(())) => {}
            Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
            Poll::Pending => return Poll::Pending,
        }
        if let Some(d) = self.desync.take() {
            let chunks = d.apply(buf);
            if chunks.len() > 1 {
                self.pending.extend(chunks);
                self.off = 0;
                if let Poll::Ready(Err(e)) = self.drain(cx) {
                    return Poll::Ready(Err(e));
                }
                return Poll::Ready(Ok(buf.len()));
            }
        }
        Pin::new(&mut self.inner).poll_write(cx, buf)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        match self.drain(cx) {
            Poll::Ready(Ok(())) => {}
            other => return other,
        }
        Pin::new(&mut self.inner).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        match self.drain(cx) {
            Poll::Ready(Ok(())) => {}
            other => return other,
        }
        Pin::new(&mut self.inner).poll_shutdown(cx)
    }
}

// ---------------------------------------------------------------------------
// Стратегии
// ---------------------------------------------------------------------------

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SniMode {
    Normal,
    MixedCase,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum IpMode {
    /// Обычный DNS (+ DoH при неудаче).
    Dns,
    /// «Чистые» IP Cloudflare.
    CleanIp,
}

#[derive(Clone, Copy, Debug)]
pub struct Strategy {
    pub id: &'static str,
    pub title: &'static str,
    pub secure: bool,
    pub port: u16,
    pub desync: Desync,
    pub sni: SniMode,
    pub ip: IpMode,
    /// Для HTTP: заголовок «hOsT:» и домен в смешанном регистре.
    pub host_trick: bool,
}


impl Strategy {
    /// Название способа на языке приложения.
    pub fn name(&self) -> &'static str {
        if !lang_en() {
            return self.title;
        }
        match self.id {
            "http" => "HTTP 80, like the original",
            "direct" => "No tricks",
            "tlsrec-spill" => "TLS records, cut inside the second + pause",
            "split-sni" => "TCP split at SNI",
            "tlsrec" => "TLS records at SNI",
            "tlsrec-split" => "TLS records + TCP split",
            "split-1" => "TCP split after 1 byte",
            "tlsrec-1" => "1-byte TLS record + split",
            "multi" => "Fine-grained SNI slicing",
            "sni-case" => "Mixed-case SNI + split",
            "port-8443" => "Port 8443 + split",
            "port-2053" => "Port 2053 + split",
            "port-2083" => "Port 2083 + split",
            "port-2096" => "Port 2096 + split",
            "clean-ip" => "Clean Cloudflare IP + split",
            "clean-ip-8443" => "Clean IP, port 8443 + split",
            "http-80" => "HTTP 80, split Host",
            "http-8080" => "HTTP 8080, split Host",
            "http-8880" => "HTTP 8880, clean IP",
            _ => self.title,
        }
    }
}

const fn tls(id: &'static str, title: &'static str, port: u16, desync: Desync, sni: SniMode, ip: IpMode) -> Strategy {
    Strategy { id, title, secure: true, port, desync, sni, ip, host_trick: false }
}

pub static STRATEGIES: &[Strategy] = &[
    // Как в исходной Android-версии: HTTP на 80. TLS к Cloudflare на мобильных
    // сетях часто замирает после первых ~16 КБ — медиа не грузятся, хотя
    // рукопожатие проходит. Поэтому при «Авто» HTTP пробуется первым.
    Strategy { id: "http", title: "HTTP 80, как в оригинале", secure: false, port: 80, desync: Desync::NONE, sni: SniMode::Normal, ip: IpMode::Dns, host_trick: false },
    tls("direct", "Без обхода", 443, Desync::NONE, SniMode::Normal, IpMode::Dns),
    tls("tlsrec-spill", "TLS-записи, разрез внутри второй + пауза", 443, D_SPILL, SniMode::Normal, IpMode::Dns),
    tls("split-sni", "TCP-разрез по SNI", 443, D_SNI_TCP, SniMode::Normal, IpMode::Dns),
    tls("tlsrec", "TLS-записи по SNI", 443, D_REC, SniMode::Normal, IpMode::Dns),
    tls("tlsrec-split", "TLS-записи + TCP-разрез", 443, D_REC_TCP, SniMode::Normal, IpMode::Dns),
    tls("split-1", "TCP-разрез после 1 байта", 443, D_FIRST, SniMode::Normal, IpMode::Dns),
    tls("tlsrec-1", "TLS-запись 1 байт + разрез", 443, D_REC_FIRST, SniMode::Normal, IpMode::Dns),
    tls("multi", "Мелкая нарезка SNI", 443, D_MANY, SniMode::Normal, IpMode::Dns),
    tls("sni-case", "SNI в разном регистре + разрез", 443, D_REC_TCP, SniMode::MixedCase, IpMode::Dns),
    tls("port-8443", "Порт 8443 + разрез", 8443, D_REC_TCP, SniMode::Normal, IpMode::Dns),
    tls("port-2053", "Порт 2053 + разрез", 2053, D_REC_TCP, SniMode::Normal, IpMode::Dns),
    tls("port-2083", "Порт 2083 + разрез", 2083, D_REC_TCP, SniMode::Normal, IpMode::Dns),
    tls("port-2096", "Порт 2096 + разрез", 2096, D_REC_TCP, SniMode::Normal, IpMode::Dns),
    tls("clean-ip", "Чистый IP Cloudflare + разрез", 443, D_SPILL, SniMode::Normal, IpMode::CleanIp),
    tls("clean-ip-8443", "Чистый IP, порт 8443 + разрез", 8443, D_SPILL, SniMode::Normal, IpMode::CleanIp),
    Strategy { id: "http-80", title: "HTTP 80, разрез Host", secure: false, port: 80, desync: D_HTTP, sni: SniMode::Normal, ip: IpMode::Dns, host_trick: true },
    Strategy { id: "http-8080", title: "HTTP 8080, разрез Host", secure: false, port: 8080, desync: D_HTTP, sni: SniMode::Normal, ip: IpMode::Dns, host_trick: true },
    Strategy { id: "http-8880", title: "HTTP 8880, чистый IP", secure: false, port: 8880, desync: D_HTTP, sni: SniMode::Normal, ip: IpMode::CleanIp, host_trick: true },
];

pub fn strategy_by_id(id: &str) -> Option<usize> {
    STRATEGIES.iter().position(|s| s.id == id)
}

// ---------------------------------------------------------------------------
// Настройки (из Kotlin)
// ---------------------------------------------------------------------------

/// 0 = выкл (как в оригинале), 1 = авто-перебор, 2 = фиксированный способ.
pub static DPI_MODE: AtomicI32 = AtomicI32::new(1);
pub static DPI_FIXED: AtomicI32 = AtomicI32::new(0);
pub static USER_CLEAN_IPS: Lazy<RwLock<Vec<String>>> = Lazy::new(|| RwLock::new(Vec::new()));

/// Подсети anycast Cloudflare — любой IP отдаёт любой проксируемый хост по SNI.
/// Подсети, где случайный IP стабильно отдаёт сайты (замерено 02.12.2026).
const CF_RANGES: &[(u32, u8)] = &[
    (0x6810_0000, 14), // 104.16.0.0/14
    (0x6819_0000, 16), // 104.25.0.0/16
    (0xAC43_0000, 16), // 172.67.0.0/16
    (0xBC72_6000, 22), // 188.114.96.0/22
];

fn random_cf_ip() -> String {
    use rand::Rng;
    let mut rng = rand::thread_rng();
    let (base, bits) = CF_RANGES[rng.gen_range(0..CF_RANGES.len())];
    let host_bits = 32 - bits as u32;
    let mut off: u32 = rng.gen_range(1..(1u32 << host_bits) - 1);
    if off & 0xff == 0 || off & 0xff == 255 {
        off ^= 7;
    }
    std::net::Ipv4Addr::from(base | off).to_string()
}

/// Запомненный рабочий чистый IP (общий для всех доменов).
static GOOD_CLEAN_IP: Lazy<RwLock<String>> = Lazy::new(|| RwLock::new(String::new()));

fn clean_ip_candidates(n: usize) -> Vec<String> {
    let mut out = Vec::new();
    let good = GOOD_CLEAN_IP.read().clone();
    if !good.is_empty() {
        out.push(good);
    }
    for ip in GOOD_IPS_TLS.read().iter().chain(GOOD_IPS_HTTP.read().iter()) {
        if !out.contains(ip) {
            out.push(ip.clone());
        }
    }
    for ip in USER_CLEAN_IPS.read().iter() {
        if !out.contains(ip) {
            out.push(ip.clone());
        }
    }
    while out.len() < n {
        out.push(random_cf_ip());
    }
    out.truncate(n.max(1));
    out
}

pub fn set_clean_ips(raw: &str) {
    let ips: Vec<String> = coerce_domain_list_str(raw)
        .into_iter()
        .filter(|s| s.parse::<std::net::Ipv4Addr>().is_ok())
        .collect();
    *USER_CLEAN_IPS.write() = ips;
}

// ---------------------------------------------------------------------------
// Кэш победителей
// ---------------------------------------------------------------------------

static WINNERS: Lazy<RwLock<HashMap<String, usize>>> = Lazy::new(|| RwLock::new(HashMap::new()));
static PROBE_LOCKS: Lazy<parking_lot::Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>> =
    Lazy::new(|| parking_lot::Mutex::new(HashMap::new()));
// v2: старые файлы могли запомнить TLS-способ, с которым не грузятся медиа.
const WINNERS_FILE: &str = "dpi-strategies-v2";

// Способ и чистые IP помним отдельно для каждой сети: у домашнего Wi-Fi и
// мобильного оператора фильтры разные.
static NETWORK: Lazy<RwLock<String>> = Lazy::new(|| RwLock::new(String::new()));
/// Растёт при каждой смене сети. Проверка, начатая в прошлой сети, не должна
/// записать свой результат в новую.
static NET_EPOCH: AtomicU64 = AtomicU64::new(0);
static NET_LOCK: parking_lot::Mutex<()> = parking_lot::const_mutex(());

pub fn net_epoch() -> u64 {
    NET_EPOCH.load(Ordering::SeqCst)
}

/// Блокировка на запись результатов; None — сеть с тех пор сменилась.
fn same_network(epoch: u64) -> Option<parking_lot::MutexGuard<'static, ()>> {
    let g = NET_LOCK.lock();
    (net_epoch() == epoch).then_some(g)
}

fn memory_path(base: &str) -> Option<std::path::PathBuf> {
    let dir = CFPROXY.read().cache_dir.clone();
    if dir.is_empty() {
        return None;
    }
    let net = NETWORK.read().clone();
    let name = if net.is_empty() { format!("{}.txt", base) } else { format!("{}-{}.txt", base, net) };
    Some(std::path::Path::new(&dir).join(name))
}

/// Телефон перешёл в другую сеть (`name`: wifi, mobile, vpn, other).
/// `reconnected` — сеть новая, даже если тип прежний. true — память сменилась.
pub fn set_network(name: &str, reconnected: bool) -> bool {
    let name: String = name.chars().filter(|c| c.is_ascii_alphanumeric()).collect();
    let _g = NET_LOCK.lock();
    if *NETWORK.read() == name && !reconnected {
        return false;
    }
    *NETWORK.write() = name.clone();
    NET_EPOCH.fetch_add(1, Ordering::SeqCst);
    GOOD_IPS_HTTP.write().clear();
    GOOD_IPS_TLS.write().clear();
    STALLED.write().clear();
    *LAST_VERIFY.lock() = None;
    reset_scan_state();
    load_winners();
    preload_good_ips();
    linfo!("DPI: сеть — {}, запомнено способов: {}" => "DPI: network - {}, methods remembered: {}",
        name, WINNERS.read().len());
    true
}

/// kws2.example.com и kws4.example.com — один и тот же путь через DPI.
fn cache_key(domain: &str) -> String {
    let d = domain.trim().to_lowercase();
    if let Some(rest) = d.strip_prefix("kws") {
        if let Some(dot) = rest.find('.') {
            if rest[..dot].chars().all(|c| c.is_ascii_digit() || c == 't' || c == 'm' || c == '-') {
                return rest[dot + 1..].to_string();
            }
        }
    }
    d
}

fn winners_path() -> Option<std::path::PathBuf> {
    memory_path(WINNERS_FILE)
}

pub fn load_winners() {
    WINNERS.write().clear();
    GOOD_CLEAN_IP.write().clear();
    let Some(p) = winners_path() else { return };
    let Ok(text) = std::fs::read_to_string(p) else { return };
    let mut w = WINNERS.write();
    for line in text.lines() {
        if let Some((k, v)) = line.split_once('=') {
            let (k, v) = (k.trim(), v.trim());
            if k == "@clean-ip" {
                *GOOD_CLEAN_IP.write() = v.to_string();
            } else if let Some(i) = strategy_by_id(v) {
                w.insert(k.to_string(), i);
            }
        }
    }
}

fn save_winners() {
    let Some(p) = winners_path() else { return };
    let mut s = String::new();
    for (k, v) in WINNERS.read().iter() {
        s.push_str(&format!("{}={}\n", k, STRATEGIES[*v].id));
    }
    let ip = GOOD_CLEAN_IP.read().clone();
    if !ip.is_empty() {
        s.push_str(&format!("@clean-ip={}\n", ip));
    }
    let _ = std::fs::write(p, s);
}

/// Забыть способы и IP для всех сетей.
pub fn clear_winners() {
    let _g = NET_LOCK.lock();
    reset_scan_state();
    GOOD_IPS_HTTP.write().clear();
    GOOD_IPS_TLS.write().clear();
    WINNERS.write().clear();
    GOOD_CLEAN_IP.write().clear();
    let dir = CFPROXY.read().cache_dir.clone();
    if dir.is_empty() {
        return;
    }
    for f in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let name = f.file_name().to_string_lossy().into_owned();
        if name.ends_with(".txt") && (name.starts_with(WINNERS_FILE) || name.starts_with(GOOD_IPS_FILE)) {
            let _ = std::fs::remove_file(f.path());
        }
    }
}

// ---------------------------------------------------------------------------
// Подключение по стратегии
// ---------------------------------------------------------------------------

fn mixed_case(s: &str) -> String {
    use rand::Rng;
    let mut rng = rand::thread_rng();
    let mut out: String = s
        .chars()
        .map(|c| if rng.gen_bool(0.5) { c.to_ascii_uppercase() } else { c.to_ascii_lowercase() })
        .collect();
    if out == s.to_lowercase() {
        // гарантируем хотя бы одну заглавную
        if let Some(pos) = out.find(|c: char| c.is_ascii_alphabetic()) {
            out.replace_range(pos..pos + 1, &out[pos..pos + 1].to_ascii_uppercase());
        }
    }
    out
}

/// Одна попытка подключения конкретной стратегией.
pub async fn connect_with(
    st: &Strategy,
    dial: &str,
    domain: &str,
    path: &str,
    timeout: Duration,
    clean_ip: Option<&str>,
) -> Result<RawWebSocket, WsError> {
    let sni = match st.sni {
        SniMode::Normal => None,
        SniMode::MixedCase => Some(mixed_case(domain)),
    };
    let dial_addr = match clean_ip {
        Some(ip) => ip.to_string(),
        None => dial.to_string(),
    };
    let (host_name, host_value) = if st.host_trick {
        ("hOsT".to_string(), mixed_case(domain))
    } else {
        ("Host".to_string(), domain.to_string())
    };
    let opts = ConnectOpts {
        dial: dial_addr,
        port: st.port,
        host_header_name: host_name,
        host_header_value: host_value,
        path: path.to_string(),
        timeout,
        sni,
        secure: st.secure,
        desync: st.desync,
    };
    ws_connect_custom(&opts, domain).await
}

/// Ответ сервера (HTTP-статус) — значит, до Cloudflare дошли и DPI ни при чём.
fn is_server_answer(e: &WsError) -> bool {
    matches!(e, WsError::Handshake(h) if h.status_code == 429 || h.status_code >= 500)
}

/// Порядок перебора: при DISABLE_SECURE (по умолчанию, как в исходной версии)
/// сначала HTTP-способы, затем TLS; иначе наоборот.
fn probe_order(allow_plain: bool) -> Vec<usize> {
    let plain_first = DISABLE_SECURE.load(Ordering::Relaxed);
    let mut v: Vec<usize> = (0..STRATEGIES.len())
        .filter(|i| applicable(&STRATEGIES[*i], allow_plain))
        .collect();
    v.sort_by_key(|i| if STRATEGIES[*i].secure == plain_first { 1 } else { 0 });
    v
}

fn applicable(st: &Strategy, allow_plain: bool) -> bool {
    if !st.secure && !allow_plain {
        return false;
    }
    true
}

async fn run_strategy(
    idx: usize,
    dial: String,
    domain: String,
    path: String,
    timeout: Duration,
) -> (usize, Result<RawWebSocket, WsError>, Option<String>) {
    let st = &STRATEGIES[idx];
    if st.ip == IpMode::CleanIp {
        // Пара IP подряд: подсети режут выборочно.
        let mut last = WsError::Other("no clean ip".into());
        for ip in clean_ip_candidates(2) {
            match connect_with(st, &dial, &domain, &path, timeout, Some(&ip)).await {
                Ok(ws) => return (idx, Ok(ws), Some(ip)),
                Err(e) => last = e,
            }
        }
        return (idx, Err(last), None);
    }
    // Сначала через проверенный по скорости IP (если поиск его нашёл),
    // при сетевой ошибке — по обычному DNS.
    if let Some(ip) = scanned_ip(st.secure) {
        match connect_with(st, &dial, &domain, &path, timeout, Some(&ip)).await {
            Ok(ws) => return (idx, Ok(ws), None),
            Err(e @ WsError::Handshake(_)) => return (idx, Err(e), None),
            Err(_) => drop_scanned_ip(&ip),
        }
    }
    (idx, connect_with(st, &dial, &domain, &path, timeout, None).await, None)
}

const PROBE_PARALLEL: usize = 3;
const PROBE_STAGGER: Duration = Duration::from_millis(250);

/// Главная точка входа: WS-подключение к домену Cloudflare с обходом DPI.
/// `dial` — IP или тот же домен. `allow_plain` — разрешены ли HTTP-способы.
pub async fn connect(
    dial: &str,
    domain: &str,
    path: &str,
    timeout: f64,
    allow_plain: bool,
) -> Result<RawWebSocket, WsError> {
    let timeout_d = crate::ws::ws_connect_timeout(timeout);
    let mode = DPI_MODE.load(Ordering::Relaxed);
    let secure_default = !DISABLE_SECURE.load(Ordering::Relaxed);

    if mode == 0 {
        return crate::ws::ws_connect_full_opts(dial, domain, path, timeout, None, Some(secure_default)).await;
    }
    if mode == 2 {
        let i = (DPI_FIXED.load(Ordering::Relaxed).max(0) as usize).min(STRATEGIES.len() - 1);
        let (_, r, ip) = run_strategy(i, dial.into(), domain.into(), path.into(), timeout_d).await;
        if let Some(ip) = ip {
            *GOOD_CLEAN_IP.write() = ip;
        }
        return r;
    }

    let key = cache_key(domain);
    let epoch = net_epoch();

    // 1. Запомненный способ.
    let cached = WINNERS.read().get(&key).copied();
    if let Some(i) = cached {
        let (_, r, ip) = run_strategy(i, dial.into(), domain.into(), path.into(), timeout_d).await;
        match r {
            Ok(ws) => {
                if let (Some(ip), Some(_g)) = (ip, same_network(epoch)) {
                    *GOOD_CLEAN_IP.write() = ip;
                }
                return Ok(ws);
            }
            Err(e) if matches!(e, WsError::Handshake(_)) => return Err(e),
            // Сеть сменилась посреди попытки — способ тут ни при чём.
            Err(e) if net_epoch() != epoch => return Err(e),
            Err(e) => {
                lwarn!("DPI: способ «{}» для {} перестал работать ({}), перебираю заново" => "DPI: method \"{}\" for {} stopped working ({}), searching again",
                    STRATEGIES[i].name(), key, e.compact());
                let mut w = WINNERS.write();
                if w.get(&key) == Some(&i) {
                    w.remove(&key);
                }
            }
        }
    }

    // 2. Перебор — один на домен, остальные ждут результата.
    let lock = PROBE_LOCKS
        .lock()
        .entry(key.clone())
        .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(())))
        .clone();
    let order = probe_order(allow_plain);
    // Перебор уже идёт в другом соединении — не ждём его (это до полуминуты,
    // Telegram за это время бросает соединение), а сразу пробуем первый способ.
    let _guard = match lock.try_lock() {
        Ok(g) => g,
        Err(_) => {
            let first = WINNERS.read().get(&key).copied().or(order.first().copied()).unwrap_or(0);
            let (_, r, _) = run_strategy(first, dial.into(), domain.into(), path.into(), timeout_d).await;
            return r;
        }
    };
    let cached = WINNERS.read().get(&key).copied();
    if let Some(i) = cached {
        let (_, r, _) = run_strategy(i, dial.into(), domain.into(), path.into(), timeout_d).await;
        return r;
    }

    let per_try = timeout_d.min(Duration::from_secs(5));
    // Общий лимит перебора: новые попытки после него не запускаем.
    let budget = Instant::now() + Duration::from_secs(15);
    let started = Instant::now();
    linfo!("DPI: подбираю способ для {} ({} вариантов)" => "DPI: picking a method for {} ({} options)", key, order.len());

    let mut set = tokio::task::JoinSet::new();
    let mut next = 0usize;
    let mut last_err: Option<WsError> = None;
    let mut server_err: Option<WsError> = None;

    loop {
        while set.len() < PROBE_PARALLEL && next < order.len() && Instant::now() < budget {
            let idx = order[next];
            next += 1;
            let (d, dm, p) = (dial.to_string(), domain.to_string(), path.to_string());
            let delay = if set.is_empty() { Duration::ZERO } else { PROBE_STAGGER };
            set.spawn(async move {
                if !delay.is_zero() {
                    tokio::time::sleep(delay).await;
                }
                run_strategy(idx, d, dm, p, per_try).await
            });
        }
        let Some(res) = set.join_next().await else { break };
        let Ok((idx, r, ip)) = res else { continue };
        match r {
            Ok(ws) => {
                set.abort_all();
                if let Some(_g) = same_network(epoch) {
                    WINNERS.write().insert(key.clone(), idx);
                    if let Some(ip) = ip {
                        *GOOD_CLEAN_IP.write() = ip;
                    }
                    save_winners();
                }
                linfo!("DPI: для {} работает «{}» ({} мс)" => "DPI: {} works with \"{}\" ({} ms)", key, STRATEGIES[idx].name(),
                    started.elapsed().as_millis());
                return Ok(ws);
            }
            Err(e) => {
                ldebug!("DPI: {} — «{}» не прошёл: {}" => "DPI: {} - \"{}\" failed: {}", key, STRATEGIES[idx].name(), e.compact());
                if is_server_answer(&e) && server_err.is_none() {
                    server_err = Some(e);
                } else {
                    last_err = Some(e);
                }
            }
        }
    }
    lwarn!("DPI: для {} ни один способ не сработал" => "DPI: no method worked for {}", key);
    Err(server_err.or(last_err).unwrap_or(WsError::Other("all DPI strategies failed".into())))
}


// ---------------------------------------------------------------------------
// Проверка воркера объёмом (как «Тест» в ПК-версии, но с объёмом)
// ---------------------------------------------------------------------------
//
// ПК-версия проверяет воркер так: на каждый DC открывает /apiws?dst=IP&dc=N
// и ждёт «101». Провайдер же может пропустить рукопожатие и заморозить
// соединение по имени (*.workers.dev в Host/SNI) после ~16–20 КБ: сообщения
// ходят, а фото и обновление чатов встают. Поэтому после «101»:
//   1. настоящий запрос к Telegram (req_pq_multi) — воркер достаёт до DC;
//   2. ~96 КБ в обе стороны ping'ами с данными — их возвращает сам
//      Cloudflare, а провайдер видит обычный поток того же соединения;
//   3. ещё один req_pq — после объёма канал к Telegram жив.
// Работает с любым кодом воркера, перезаливать не нужно.

/// DC и адреса для проверки — те же, что в ПК-версии.
pub const CHECK_DCS: &[(i32, &str)] = &[
    (1, "149.154.175.50"),
    (2, "149.154.167.51"),
    (3, "149.154.175.100"),
    (4, "149.154.167.91"),
    (5, "149.154.171.5"),
    (203, "91.105.192.100"),
];

fn check_path(dc: i32, ip: &str) -> String {
    format!("/apiws?dst={}&dc={}&media=0", ip, dc)
}

const VOL_BYTES: usize = 96 * 1024;
const PING_DATA: usize = 125;
const PING_WINDOW: u64 = 48;
const VOL_STALL: Duration = Duration::from_secs(6);
const VOL_LIMIT: Duration = Duration::from_secs(25);
const NO_PONG: Duration = Duration::from_secs(4);
const TG_WAIT: Duration = Duration::from_secs(8);
/// Ниже этого объёма заморозку «по 16–20 КБ» не увидеть.
const VOL_MIN: usize = 24 * 1024;

/// req_pq_multi в обёртке «intermediate»: безобидный первый шаг обмена
/// ключами, DC отвечает на него resPQ (~100 байт).
fn req_pq_packet() -> Vec<u8> {
    use rand::RngCore;
    static LAST_MID: Lazy<parking_lot::Mutex<u64>> = Lazy::new(|| parking_lot::Mutex::new(0));
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default();
    let frac = ((now.subsec_nanos() as u64) << 32) / 1_000_000_000;
    let mut mid = ((now.as_secs() << 32) | frac) & !3;
    {
        let mut l = LAST_MID.lock();
        if mid <= *l {
            mid = *l + 4;
        }
        *l = mid;
    }
    let mut nonce = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut nonce);
    let mut msg = Vec::with_capacity(44);
    msg.extend_from_slice(&40u32.to_le_bytes());
    msg.extend_from_slice(&0u64.to_le_bytes());
    msg.extend_from_slice(&mid.to_le_bytes());
    msg.extend_from_slice(&20u32.to_le_bytes());
    msg.extend_from_slice(&0xbe7e_8ef1u32.to_le_bytes());
    msg.extend_from_slice(&nonce);
    msg
}

enum TgReply {
    Ok,
    Error(i32),
    Other,
}

/// Ждёт один пакет Telegram («intermediate») из сообщений WS.
async fn tg_answer(
    rx: &mut tokio::sync::mpsc::Receiver<Vec<u8>>,
    buf: &mut Vec<u8>,
    wait: Duration,
) -> Option<TgReply> {
    let deadline = Instant::now() + wait;
    loop {
        if buf.len() >= 4 {
            let l = u32::from_le_bytes([buf[0], buf[1], buf[2], buf[3]]) as usize;
            if l > 64 * 1024 {
                return Some(TgReply::Other);
            }
            if buf.len() >= 4 + l {
                let p: Vec<u8> = buf[4..4 + l].to_vec();
                buf.drain(..4 + l);
                if l == 4 {
                    return Some(TgReply::Error(i32::from_le_bytes([p[0], p[1], p[2], p[3]])));
                }
                if l >= 24 && p[20..24] == 0x0516_2463u32.to_le_bytes() {
                    return Some(TgReply::Ok);
                }
                return Some(TgReply::Other);
            }
        }
        let left = deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return None;
        }
        match tokio::time::timeout(left, rx.recv()).await {
            Ok(Some(d)) => buf.extend_from_slice(&d),
            _ => return None,
        }
    }
}

enum Vol {
    /// Подключились, но Telegram через воркер не ответил.
    NoTelegram(String),
    /// Данные замерли: сколько прошло (отправлено, получено).
    Frozen(usize, usize),
    /// Cloudflare не вернул ping, а запросами к Telegram объём не набрали.
    Short(usize, usize),
    Ok(usize, usize),
}

fn kb(n: usize) -> usize {
    (n + 512) / 1024
}

async fn volume_check(ws: RawWebSocket) -> Vol {
    let ws = Arc::new(ws);
    let (tx, mut rx) = tokio::sync::mpsc::channel::<Vec<u8>>(64);
    let reader = {
        let ws = ws.clone();
        tokio::spawn(async move {
            while let Ok(d) = ws.recv().await {
                if tx.send(d).await.is_err() {
                    break;
                }
            }
        })
    };
    let res = volume_inner(&ws, &mut rx).await;
    reader.abort();
    ws.close().await;
    res
}

async fn volume_inner(ws: &RawWebSocket, rx: &mut tokio::sync::mpsc::Receiver<Vec<u8>>) -> Vol {
    let mut buf = Vec::new();
    let mut first = vec![0xee; 4];
    first.extend_from_slice(&req_pq_packet());
    if let Err(e) = ws.send(&first).await {
        return Vol::NoTelegram(e.compact());
    }
    let mut up = first.len() + 6;
    let mut down = 0usize;
    match tg_answer(rx, &mut buf, TG_WAIT).await {
        Some(TgReply::Ok) => down += 106,
        Some(TgReply::Error(c)) => return Vol::NoTelegram(tr!("Telegram ответил ошибкой {}" => "Telegram answered with error {}", c)),
        Some(TgReply::Other) => return Vol::NoTelegram(tr!("ответ не похож на Telegram" => "the answer doesn't look like Telegram")),
        None if ws.is_closed() => return Vol::NoTelegram(tr!("воркер закрыл соединение" => "the worker closed the connection")),
        None => return Vol::NoTelegram(tr!("Telegram не ответил" => "Telegram didn't answer")),
    }

    // Объём ping'ами: окно в PING_WINDOW штук, чтобы не ждать каждый.
    let total = (VOL_BYTES / PING_DATA) as u64;
    let base = ws.pong_count();
    let started = Instant::now();
    let mut sent = 0u64;
    let mut last_got = 0u64;
    let mut last_move = Instant::now();
    let mut payload = [0u8; PING_DATA];
    loop {
        let got = ws.pong_count().saturating_sub(base);
        let (u, d) = (up + sent as usize * (PING_DATA + 6), down + got as usize * (PING_DATA + 2));
        if got >= total {
            up = u;
            down = d;
            break;
        }
        if got != last_got {
            last_got = got;
            last_move = Instant::now();
        }
        if got == 0 && !ws.is_closed() && last_move.elapsed() >= NO_PONG {
            return pq_volume(ws, rx, &mut buf, up, down).await;
        }
        if ws.is_closed() || last_move.elapsed() >= VOL_STALL || started.elapsed() >= VOL_LIMIT {
            return Vol::Frozen(u, d);
        }
        while sent < total && sent - got < PING_WINDOW {
            use rand::RngCore;
            rand::thread_rng().fill_bytes(&mut payload);
            if ws.send_ping_payload(&payload).await.is_err() {
                return Vol::Frozen(u, d);
            }
            sent += 1;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }

    // После объёма канал к Telegram жив?
    if ws.send(&req_pq_packet()).await.is_err() {
        return Vol::Frozen(up, down);
    }
    match tg_answer(rx, &mut buf, TG_WAIT).await {
        Some(TgReply::Ok) => Vol::Ok(up + 50, down + 106),
        _ => Vol::Frozen(up, down),
    }
}

/// Запасной путь, если Cloudflare не возвращает ping: запросы к Telegram по
/// одному (параллельно DC не отвечает), пока не наберём объём или время.
async fn pq_volume(
    ws: &RawWebSocket,
    rx: &mut tokio::sync::mpsc::Receiver<Vec<u8>>,
    buf: &mut Vec<u8>,
    mut up: usize,
    mut down: usize,
) -> Vol {
    let until = Instant::now() + Duration::from_secs(20);
    while down < VOL_MIN && Instant::now() < until {
        if ws.send(&req_pq_packet()).await.is_err() {
            return Vol::Frozen(up, down);
        }
        up += 50;
        match tg_answer(rx, buf, TG_WAIT).await {
            Some(TgReply::Ok) => down += 106,
            _ => return Vol::Frozen(up, down),
        }
    }
    if down >= VOL_MIN { Vol::Ok(up, down) } else { Vol::Short(up, down) }
}

fn vol_text(v: &Vol) -> (bool, String) {
    match v {
        Vol::Ok(u, d) => (true, tr!("прошло ↑{} КБ ↓{} КБ, Telegram отвечает" => "↑{} KB ↓{} KB passed, Telegram answers", kb(*u), kb(*d))),
        Vol::Frozen(u, d) => (false, tr!(
            "данные замирают: прошло ↑{} КБ ↓{} КБ — провайдер режет по объёму" => "data freezes: ↑{} KB ↓{} KB passed, the provider cuts by volume", kb(*u), kb(*d)
        )),
        Vol::Short(_, d) => (false, tr!(
            "Cloudflare не вернул ping, запросами к Telegram прошло только {} КБ — заморозку не проверить" => "Cloudflare didn't return pings and only {} KB passed as Telegram requests, can't check for freezing", kb(*d)
        )),
        Vol::NoTelegram(e) => (false, tr!("воркер подключился, но {}" => "the worker connected, but {}", e)),
    }
}

/// Проверка воркера по всем DC, как в ПК-версии, плюс объём.
/// Подключение — текущим способом обхода (режим «Авто»/выбранный/выкл).
pub async fn check_worker(domain: &str) -> String {
    let domain = domain.trim().trim_start_matches("https://").trim_start_matches("http://")
        .trim_end_matches('/').to_lowercase();
    let t_all = Instant::now();
    let mut set = tokio::task::JoinSet::new();
    for (n, (dc, ip)) in CHECK_DCS.iter().copied().enumerate() {
        let d = domain.clone();
        set.spawn(async move {
            // Первый подключается один: в «Авто» он подберёт способ для всех.
            if n > 0 {
                tokio::time::sleep(Duration::from_millis(300 + 150 * n as u64)).await;
            }
            let t0 = Instant::now();
            let (ok, text) = match connect(&d, &d, &check_path(dc, ip), 10.0, true).await {
                Ok(ws) => {
                    let peer = ws.peer_ip();
                    let v = volume_check(ws).await;
                    if matches!(v, Vol::Frozen(..)) && !peer.is_empty() {
                        lwarn!("DPI: проверка воркера — DC{} замирает через {}" => "DPI: worker check - DC{} freezes via {}", dc, peer);
                    }
                    vol_text(&v)
                }
                Err(WsError::Handshake(h)) if h.status_code == 403 => {
                    (false, tr!("воркер не пускает к этому DC (403) — скопируйте код воркера заново" => "the worker doesn't allow this DC (403), copy the worker code again"))
                }
                Err(WsError::Handshake(h)) => (false, tr!("воркер ответил {}" => "the worker answered {}", h.status_code)),
                Err(e) => (false, tr!("не подключается: {}" => "doesn't connect: {}", e.compact())),
            };
            (dc, ok, t0.elapsed().as_millis(), text)
        });
    }
    let mut rows = Vec::new();
    while let Some(r) = set.join_next().await {
        if let Ok(r) = r {
            rows.push(r);
        }
    }
    let pos = |dc: i32| CHECK_DCS.iter().position(|(x, _)| *x == dc).unwrap_or(99);
    rows.sort_by_key(|r| pos(r.0));
    let ok_n = rows.iter().filter(|r| r.1).count();

    let method = match DPI_MODE.load(Ordering::Relaxed) {
        0 => tr!("без обхода" => "no tricks"),
        2 => {
            let i = (DPI_FIXED.load(Ordering::Relaxed).max(0) as usize).min(STRATEGIES.len() - 1);
            STRATEGIES[i].name().to_string()
        }
        _ => WINNERS.read().get(&cache_key(&domain)).map(|i| STRATEGIES[*i].name().to_string())
            .unwrap_or_else(|| tr!("авто" => "auto")),
    };
    linfo!("DPI: проверка воркера {} — данные проходят на {} из {} DC (способ «{}»)" => "DPI: worker check {} - data gets through on {} of {} DCs (method \"{}\")",
        domain, ok_n, rows.len(), method);
    let mut items = vec![format!(
        "{{\"id\":\"worker\",\"title\":\"{}\",\"ok\":{},\"ms\":{},\"error\":\"{}\"}}",
        json_escape(&tr!("Способ: {}" => "Method: {}", method)),
        ok_n == rows.len() && !rows.is_empty(),
        t_all.elapsed().as_millis(),
        if ok_n == rows.len() {
            String::new()
        } else {
            json_escape(&tr!("попробуйте «Проверить все способы»; если не поможет ни один — свой домен у воркера" => "try \"Test all methods\"; if none helps, attach your own domain to the worker"))
        }
    )];
    for (dc, ok, ms, text) in rows {
        linfo!("DPI:   {} DC{} — {} ({} мс)" => "DPI:   {} DC{} - {} ({} ms)", if ok { "+" } else { "-" }, dc, text, ms);
        items.push(format!(
            "{{\"id\":\"dc{}\",\"title\":\"DC{}\",\"ok\":{},\"ms\":{},\"error\":\"{}\"}}",
            dc, dc, ok, ms, json_escape(&text)
        ));
    }
    format!("[{}]", items.join(","))
}

// Проверка способа объёмом — для подбора (verify_worker, probe_all).
enum Echo {
    /// Воркер отказывает в /apiws: код воркера не тот.
    Unsupported,
    /// Не удалось подключиться этим способом.
    NoConnect(String),
    /// Подключились, но данные не прошли (сколько пришло).
    Frozen(usize),
    Ok,
}

async fn echo_once(idx: usize, domain: &str, ip: Option<String>) -> Echo {
    let st = &STRATEGIES[idx];
    let (dc, dst) = CHECK_DCS[1];
    let path = check_path(dc, dst);
    let ws = match connect_with(st, domain, domain, &path, Duration::from_secs(6), ip.as_deref()).await {
        Ok(ws) => ws,
        Err(WsError::Handshake(h)) if h.status_code < 500 && h.status_code != 429 => {
            return Echo::Unsupported
        }
        Err(e) => return Echo::NoConnect(e.compact()),
    };
    match volume_check(ws).await {
        Vol::Ok(..) => Echo::Ok,
        Vol::Frozen(_, d) | Vol::Short(_, d) => Echo::Frozen(d),
        Vol::NoTelegram(_) => Echo::Frozen(0),
    }
}

/// Эхо-проверка способа: отдельный IP Cloudflare на каждый способ, чтобы
/// заморозка одного не портила проверку другого; при неудачном IP — ещё один.
async fn echo_check(idx: usize, domain: String) -> (Echo, Option<String>) {
    let mut last = Echo::NoConnect(tr!("нет IP" => "no IP"));
    // Сначала IP, прошедшие поиск (проверены разрезанным ClientHello),
    // случайные — только если поиск ничего не нашёл.
    let list = if STRATEGIES[idx].secure { &GOOD_IPS_TLS } else { &GOOD_IPS_HTTP };
    let mut ips: Vec<String> = list.read().iter().filter(|ip| !is_stalled_ip(ip)).take(2).cloned().collect();
    while ips.len() < 2 {
        ips.push(random_cf_ip());
    }
    for ip in ips {
        if is_stalled_ip(&ip) {
            continue;
        }
        match echo_once(idx, &domain, Some(ip.clone())).await {
            Echo::Ok => return (Echo::Ok, Some(ip)),
            Echo::NoConnect(e) => last = Echo::NoConnect(e),
            other => return (other, Some(ip)),
        }
    }
    (last, None)
}

/// Запомнить способ и IP, прошедшие эхо-проверку.
fn remember_echo_winner(epoch: u64, domain: &str, idx: usize, ip: Option<String>) {
    let Some(_g) = same_network(epoch) else { return };
    WINNERS.write().insert(cache_key(domain), idx);
    if let Some(ip) = ip {
        let list = if STRATEGIES[idx].secure { &GOOD_IPS_TLS } else { &GOOD_IPS_HTTP };
        let mut l = list.write();
        l.retain(|x| x != &ip);
        l.insert(0, ip.clone());
        drop(l);
        if STRATEGIES[idx].ip == IpMode::CleanIp {
            *GOOD_CLEAN_IP.write() = ip;
        }
        save_good_ips();
    }
    save_winners();
}

static VERIFY_LOCK: Lazy<tokio::sync::Mutex<()>> = Lazy::new(|| tokio::sync::Mutex::new(()));
static LAST_VERIFY: Lazy<parking_lot::Mutex<Option<Instant>>> = Lazy::new(|| parking_lot::Mutex::new(None));

/// Проверяет объёмом текущий способ воркера и, если он замерзает, подбирает
/// другой. Возвращает true, если способ сменился (пул стоит пересоздать).
pub async fn verify_worker(domain: &str, force: bool) -> bool {
    if DPI_MODE.load(Ordering::Relaxed) != 1 {
        return false;
    }
    let _g = VERIFY_LOCK.lock().await;
    if !force {
        if let Some(t) = *LAST_VERIFY.lock() {
            if t.elapsed() < Duration::from_secs(120) {
                return false;
            }
        }
    }
    *LAST_VERIFY.lock() = Some(Instant::now());
    let epoch = net_epoch();
    let started = Instant::now();
    let key = cache_key(domain);
    let order = probe_order(true);
    let current = WINNERS.read().get(&key).copied().or(order.first().copied()).unwrap_or(0);

    match echo_check(current, domain.to_string()).await {
        (Echo::Unsupported, _) => {
            lwarn!("DPI: воркер {} отказывает в /apiws — скопируйте код воркера заново" => "DPI: worker {} refuses /apiws - copy the worker code again", key);
            return false;
        }
        (Echo::Ok, ip) => {
            linfo!("DPI: «{}» для {} пропускает {} КБ в обе стороны" => "DPI: \"{}\" for {} passes {} KB both ways", STRATEGIES[current].name(), key, VOL_BYTES / 1024);
            remember_echo_winner(epoch, domain, current, ip);
            return false;
        }
        (Echo::Frozen(n), _) => lwarn!(
            "DPI: «{}» для {} — данные замирают ({} КБ из {}), подбираю другой способ" => "DPI: \"{}\" for {} - data freezes ({} KB of {}), picking another method",
            STRATEGIES[current].name(), key, kb(n), VOL_BYTES / 1024
        ),
        (Echo::NoConnect(e), _) => lwarn!(
            "DPI: «{}» для {} не подключается ({}), подбираю другой способ" => "DPI: \"{}\" for {} doesn't connect ({}), picking another method",
            STRATEGIES[current].name(), key, e
        ),
    }

    let mut set = tokio::task::JoinSet::new();
    let mut next = 0usize;
    let budget = Instant::now() + Duration::from_secs(45);
    let rest: Vec<usize> = order.into_iter().filter(|i| *i != current).collect();
    let mut passed: Vec<(usize, Option<String>)> = Vec::new();
    loop {
        while set.len() < PROBE_PARALLEL && next < rest.len() && Instant::now() < budget && passed.is_empty() {
            let idx = rest[next];
            next += 1;
            let d = domain.to_string();
            set.spawn(async move { (idx, echo_check(idx, d).await) });
        }
        let Some(r) = set.join_next().await else { break };
        let Ok((idx, (res, ip))) = r else { continue };
        match res {
            Echo::Ok => passed.push((idx, ip)),
            Echo::Frozen(n) => ldebug!("DPI: {} — «{}» замирает ({} КБ)" => "DPI: {} - \"{}\" freezes ({} KB)", key, STRATEGIES[idx].name(), n / 1024),
            Echo::NoConnect(e) => ldebug!("DPI: {} — «{}» не подключается: {}" => "DPI: {} - \"{}\" doesn't connect: {}", key, STRATEGIES[idx].name(), e),
            Echo::Unsupported => {}
        }
    }
    // Из прошедших — первый по порядку перебора.
    let pos = |i: usize| rest.iter().position(|x| *x == i).unwrap_or(usize::MAX);
    passed.sort_by_key(|(i, _)| pos(*i));
    if let Some((idx, ip)) = passed.into_iter().next() {
        linfo!(
            "DPI: для {} выбран «{}» — данные проходят ({} мс)" => "DPI: {} now uses \"{}\" - data gets through ({} ms)",
            key, STRATEGIES[idx].name(), started.elapsed().as_millis()
        );
        remember_echo_winner(epoch, domain, idx, ip);
        return true;
    }
    lwarn!(
        "DPI: для {} ни один способ не пропускает данные дальше ~20 КБ. Поможет свой домен у воркера (Settings → Domains & Routes)" => "DPI: no method for {} passes more than ~20 KB. Attach your own domain to the worker (Settings → Domains & Routes)",
        key
    );
    false
}

// ---------------------------------------------------------------------------
// Поиск «чистых» IP Cloudflare по скорости
// ---------------------------------------------------------------------------
//
// У части провайдеров соединение с IP Cloudflare замирает после ~16–20 КБ
// входящих данных, независимо от протокола и SNI: сообщения уходят, а фото,
// видео и обновление чатов встают. Заморозка действует не на все подсети,
// поэтому проверяем IP скачиванием 64 КБ и ходим только через прошедшие.

const SPEED_HOST: &str = "speed.cloudflare.com";
const SPEED_BYTES: usize = 64 * 1024;
const SCAN_WANT: usize = 3;

/// Крупные сайты на Cloudflare — источник адресов из «нетронутых» диапазонов.
const CF_SITES: &[&str] = &[
    "cdnjs.cloudflare.com",
    "www.npmjs.com",
    "registry.npmjs.org",
    "unpkg.com",
    "developers.cloudflare.com",
    "www.cloudflare.com",
    "blog.cloudflare.com",
    "discord.com",
];
/// Адреса, которые уже проходили у других на мобильных сетях.
const CF_SEED_IPS: &[&str] = &["8.6.112.0", "8.47.69.0", "8.6.112.6", "8.47.69.6"];

/// Все IPv4 сайтов из CF_SITES (системный DNS, при неудаче — DoH).
async fn site_ips() -> Vec<String> {
    let mut set = tokio::task::JoinSet::new();
    for h in CF_SITES {
        let h = h.to_string();
        set.spawn(async move {
            let mut v: Vec<String> = Vec::new();
            if let Ok(Ok(addrs)) = tokio::time::timeout(
                Duration::from_secs(3),
                tokio::net::lookup_host(format!("{}:443", h)),
            )
            .await
            {
                for a in addrs {
                    if a.is_ipv4() {
                        v.push(a.ip().to_string());
                    }
                }
            }
            if v.is_empty() {
                if let Some(ip) = crate::cfproxy::resolve_doh(&h).await {
                    v.push(ip);
                }
            }
            v
        });
    }
    let mut out: Vec<String> = Vec::new();
    while let Some(r) = set.join_next().await {
        for ip in r.unwrap_or_default() {
            if !out.contains(&ip) {
                out.push(ip);
            }
        }
    }
    for ip in CF_SEED_IPS {
        if !out.iter().any(|x| x == ip) {
            out.push(ip.to_string());
        }
    }
    out
}

/// Все подсети Cloudflare (IPv4) — для разнообразия кандидатов.
const CF_ALL_RANGES: &[(u32, u8)] = &[
    (0xADF5_3000, 20), // 173.245.48.0/20
    (0x6715_F400, 22), // 103.21.244.0/22
    (0x6716_C800, 22), // 103.22.200.0/22
    (0x671F_0400, 22), // 103.31.4.0/22
    (0x8D65_4000, 18), // 141.101.64.0/18
    (0x6CA2_C000, 18), // 108.162.192.0/18
    (0xBE5D_F000, 20), // 190.93.240.0/20
    (0xBC72_6000, 20), // 188.114.96.0/20
    (0xC5EA_F000, 22), // 197.234.240.0/22
    (0xC629_8000, 17), // 198.41.128.0/17
    (0xA29E_0000, 15), // 162.158.0.0/15
    (0x6810_0000, 13), // 104.16.0.0/13
    (0x6818_0000, 14), // 104.24.0.0/14
    (0xAC40_0000, 13), // 172.64.0.0/13
    (0x8300_4800, 22), // 131.0.72.0/22
];

fn random_ip_in(ranges: &[(u32, u8)]) -> String {
    use rand::Rng;
    let mut rng = rand::thread_rng();
    let (base, bits) = ranges[rng.gen_range(0..ranges.len())];
    let host_bits = 32 - bits as u32;
    let mut off: u32 = rng.gen_range(1..(1u32 << host_bits) - 1);
    if off & 0xff == 0 || off & 0xff == 255 {
        off ^= 7;
    }
    std::net::Ipv4Addr::from(base | off).to_string()
}

static GOOD_IPS_HTTP: Lazy<RwLock<Vec<String>>> = Lazy::new(|| RwLock::new(Vec::new()));
static GOOD_IPS_TLS: Lazy<RwLock<Vec<String>>> = Lazy::new(|| RwLock::new(Vec::new()));
static LAST_SCAN: Lazy<parking_lot::Mutex<Option<Instant>>> = Lazy::new(|| parking_lot::Mutex::new(None));
static SCAN_LOCK: Lazy<tokio::sync::Mutex<()>> = Lazy::new(|| tokio::sync::Mutex::new(()));
const GOOD_IPS_FILE: &str = "cf-good-ips";
const RESCAN_EVERY: Duration = Duration::from_secs(20 * 60);

/// Лучший проверенный IP для протокола (если поиск что-то нашёл).
pub fn scanned_ip(secure: bool) -> Option<String> {
    let l = if secure { GOOD_IPS_TLS.read() } else { GOOD_IPS_HTTP.read() };
    l.first().cloned()
}

/// IP не выдержал реального соединения — убираем из списка.
pub fn drop_scanned_ip(ip: &str) {
    GOOD_IPS_HTTP.write().retain(|x| x != ip);
    GOOD_IPS_TLS.write().retain(|x| x != ip);
}

/// IP, на которых сессия зависла: 10 минут не используем и не проверяем.
static STALLED: Lazy<RwLock<HashMap<String, Instant>>> = Lazy::new(|| RwLock::new(HashMap::new()));
const STALL_BAN: Duration = Duration::from_secs(10 * 60);

pub fn is_stalled_ip(ip: &str) -> bool {
    if ip.is_empty() {
        return false;
    }
    matches!(STALLED.read().get(ip), Some(t) if t.elapsed() < STALL_BAN)
}

/// Сессия через этот IP замерла: убираем его, при пустом списке ищем заново.
pub fn report_stall(ip: &str) {
    if ip.is_empty() {
        return;
    }
    STALLED.write().insert(ip.to_string(), Instant::now());
    drop_scanned_ip(ip);
    save_good_ips();
    let empty = GOOD_IPS_HTTP.read().is_empty() || GOOD_IPS_TLS.read().is_empty();
    lwarn!("DPI: соединение через {} замерло, IP исключён на 10 минут" => "DPI: connection via {} froze, the IP is excluded for 10 minutes", ip);
    // Проверяем объёмом способ воркеров (не чаще раза в 2 минуты).
    if DPI_MODE.load(Ordering::Relaxed) == 1 {
        let hosts = CF_WORKER_DOMAINS.read().clone();
        tokio::spawn(async move {
            for h in hosts {
                verify_worker(&h, false).await;
            }
        });
    }
    if empty && DPI_MODE.load(Ordering::Relaxed) != 0 {
        reset_scan_state();
        let hosts = CF_WORKER_DOMAINS.read().clone();
        tokio::spawn(async move {
            ensure_scanned(&hosts).await;
        });
    }
}

/// Сразу при запуске берём IP, найденные в прошлый раз, — чтобы первые
/// соединения Telegram не шли через адреса провайдера до конца поиска.
pub fn preload_good_ips() {
    let Some(p) = good_ips_path() else { return };
    let Ok(t) = std::fs::read_to_string(p) else { return };
    let (mut h, mut tl) = (Vec::new(), Vec::new());
    for l in t.lines() {
        if let Some((k, v)) = l.split_once('=') {
            let v = v.trim().to_string();
            if v.parse::<std::net::Ipv4Addr>().is_err() {
                continue;
            }
            match k.trim() {
                "http" => h.push(v),
                "tls" => tl.push(v),
                _ => {}
            }
        }
    }
    *GOOD_IPS_HTTP.write() = h;
    *GOOD_IPS_TLS.write() = tl;
}

fn good_ips_path() -> Option<std::path::PathBuf> {
    memory_path(GOOD_IPS_FILE)
}

fn load_good_ips() -> Vec<String> {
    let Some(p) = good_ips_path() else { return Vec::new() };
    let Ok(t) = std::fs::read_to_string(p) else { return Vec::new() };
    t.lines()
        .filter_map(|l| l.split_once('=').map(|(_, v)| v.trim().to_string()))
        .filter(|ip| ip.parse::<std::net::Ipv4Addr>().is_ok())
        .collect()
}

fn save_good_ips() {
    let Some(p) = good_ips_path() else { return };
    let mut s = String::new();
    for ip in GOOD_IPS_HTTP.read().iter() {
        s.push_str(&format!("http={}\n", ip));
    }
    for ip in GOOD_IPS_TLS.read().iter() {
        s.push_str(&format!("tls={}\n", ip));
    }
    let _ = std::fs::write(p, s);
}

/// Обмен с speed.cloudflare.com: скачать 64 КБ или отправить 64 КБ и
/// дождаться ответа 200. Заморозка бывает в обе стороны: при отправке фото
/// данные уходят в буфер ядра, а ответа нет.
async fn speed_exchange<S>(mut s: S, upload: bool) -> Option<bool>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let mut buf = vec![0u8; 16384];
    if upload {
        let head = format!(
            "POST /__up HTTP/1.1\r\nHost: {}\r\nUser-Agent: Mozilla/5.0\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            SPEED_HOST, SPEED_BYTES
        );
        s.write_all(head.as_bytes()).await.ok()?;
        let zeros = vec![0u8; 8192];
        let mut sent = 0;
        while sent < SPEED_BYTES {
            s.write_all(&zeros).await.ok()?;
            sent += zeros.len();
        }
        s.flush().await.ok()?;
        let mut got = Vec::new();
        loop {
            let n = s.read(&mut buf).await.ok()?;
            if n == 0 {
                break;
            }
            got.extend_from_slice(&buf[..n]);
            if got.len() >= 12 {
                break;
            }
        }
        Some(got.starts_with(b"HTTP/1.1 200") || got.starts_with(b"HTTP/1.0 200"))
    } else {
        let req = format!(
            "GET /__down?bytes={} HTTP/1.1\r\nHost: {}\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n",
            SPEED_BYTES, SPEED_HOST
        );
        s.write_all(req.as_bytes()).await.ok()?;
        let mut got = 0usize;
        loop {
            let n = s.read(&mut buf).await.ok()?;
            if n == 0 {
                break;
            }
            got += n;
            if got >= SPEED_BYTES {
                break;
            }
        }
        Some(got >= SPEED_BYTES)
    }
}

async fn speed_ok(ip: String, secure: bool, upload: bool) -> bool {
    let fut = async move {
        let port = if secure { 443 } else { 80 };
        let tcp = TcpStream::connect((ip.as_str(), port)).await.ok()?;
        let _ = tcp.set_nodelay(true);
        // Проверяем так же, как ходит трафик воркера: с разрезанным
        // ClientHello / Host. Без разреза ТСПУ видит «хорошее» имя
        // speed.cloudflare.com и пропускает почти любой IP, а трафик
        // воркера на том же IP потом замирает.
        if secure {
            let tls = crate::ws::tls_connector()
                .connect(crate::ws::server_name_pub(SPEED_HOST), DpiStream::new(tcp, D_SPILL))
                .await
                .ok()?;
            speed_exchange(tls, upload).await
        } else {
            speed_exchange(DpiStream::new(tcp, D_HTTP), upload).await
        }
    };
    matches!(tokio::time::timeout(Duration::from_secs(6), fut).await, Ok(Some(true)))
}

/// Ищет IP Cloudflare, через которые проходит больше 16 КБ.
/// Возвращает (найдено для HTTP, найдено для TLS, проверено кандидатов).
pub async fn scan_clean_ips(extra_hosts: &[String]) -> (usize, usize, usize) {
    let _g = SCAN_LOCK.lock().await;
    // Пока ждали, поиск уже прошёл в другом месте — не повторяем.
    if LAST_SCAN.lock().map_or(false, |t| t.elapsed() < Duration::from_secs(30)) {
        let (h, t) = (GOOD_IPS_HTTP.read().len(), GOOD_IPS_TLS.read().len());
        return (h, t, 0);
    }
    let started = Instant::now();
    let epoch = net_epoch();

    let mut cands: Vec<String> = Vec::new();
    let mut push = |ip: String, v: &mut Vec<String>| {
        if ip.parse::<std::net::Ipv4Addr>().is_ok() && !v.contains(&ip) && !is_stalled_ip(&ip) {
            v.push(ip);
        }
    };
    for ip in USER_CLEAN_IPS.read().clone() {
        push(ip, &mut cands);
    }
    for ip in GOOD_IPS_HTTP.read().clone().into_iter().chain(GOOD_IPS_TLS.read().clone()) {
        push(ip, &mut cands);
    }
    for ip in load_good_ips() {
        push(ip, &mut cands);
    }
    // Адреса крупных сайтов на Cloudflare: часто это диапазоны, которые
    // провайдер не режет, а Cloudflare по любому своему адресу отвечает
    // за любой свой домен (наш воркер в том числе).
    for ip in site_ips().await {
        push(ip, &mut cands);
    }
    for h in extra_hosts {
        if let Ok(Ok(addrs)) = tokio::time::timeout(
            Duration::from_secs(2),
            tokio::net::lookup_host(format!("{}:443", h)),
        )
        .await
        {
            for a in addrs {
                push(a.ip().to_string(), &mut cands);
            }
        }
    }
    for i in 0..48 {
        let ip = if i % 2 == 0 { random_cf_ip() } else { random_ip_in(CF_ALL_RANGES) };
        push(ip, &mut cands);
    }

    let mut http: Vec<String> = Vec::new();
    let mut tls: Vec<String> = Vec::new();
    let mut tested = 0usize;
    // Для диагностики: сколько IP прошли только скачивание / только отправку.
    let (mut dn_h, mut up_h, mut dn_t, mut up_t) = (0usize, 0usize, 0usize, 0usize);
    let mut set = tokio::task::JoinSet::new();
    let mut next = 0usize;
    let budget = started + Duration::from_secs(25);
    loop {
        while set.len() < 12 && next < cands.len() && Instant::now() < budget
            && (http.len() < SCAN_WANT || tls.len() < SCAN_WANT)
        {
            let ip = cands[next].clone();
            next += 1;
            set.spawn(async move {
                let (dh, uh, dt, ut) = tokio::join!(
                    speed_ok(ip.clone(), false, false),
                    speed_ok(ip.clone(), false, true),
                    speed_ok(ip.clone(), true, false),
                    speed_ok(ip.clone(), true, true),
                );
                (ip, dh, uh, dt, ut)
            });
        }
        let Some(r) = set.join_next().await else { break };
        let Ok((ip, dh, uh, dt, ut)) = r else { continue };
        tested += 1;
        dn_h += dh as usize;
        up_h += uh as usize;
        dn_t += dt as usize;
        up_t += ut as usize;
        let (h, t) = (dh && uh, dt && ut);
        if h && !http.contains(&ip) {
            http.push(ip.clone());
        }
        if t && !tls.contains(&ip) {
            tls.push(ip.clone());
        }
        if http.len() >= SCAN_WANT && tls.len() >= SCAN_WANT {
            set.abort_all();
            break;
        }
    }
    let (nh, nt) = (http.len(), tls.len());
    // Искали в прошлой сети — для новой эти адреса ничего не значат.
    let Some(_net) = same_network(epoch) else { return (nh, nt, tested) };
    if nh > 0 || nt > 0 {
        *GOOD_IPS_HTTP.write() = http;
        *GOOD_IPS_TLS.write() = tls;
        save_good_ips();
    }
    *LAST_SCAN.lock() = Some(Instant::now());
    linfo!(
        "DPI: IP Cloudflare — проверено {}, проходят HTTP {}, HTTPS {} (скачивание {}/{}, отправка {}/{}) ({} мс)" => "DPI: Cloudflare IPs - {} checked, HTTP passes {}, HTTPS {} (download {}/{}, upload {}/{}) ({} ms)",
        tested, nh, nt, dn_h, dn_t, up_h, up_t, started.elapsed().as_millis()
    );
    (nh, nt, tested)
}

/// Поиск при запуске и раз в 20 минут. При выключенном обходе — ничего.
pub async fn ensure_scanned(extra_hosts: &[String]) {
    if DPI_MODE.load(Ordering::Relaxed) == 0 {
        return;
    }
    let due = match *LAST_SCAN.lock() {
        None => true,
        Some(t) => t.elapsed() > RESCAN_EVERY,
    };
    if due {
        scan_clean_ips(extra_hosts).await;
    }
}

pub fn reset_scan_state() {
    *LAST_SCAN.lock() = None;
}

// ---------------------------------------------------------------------------
// Проверка всех способов (кнопка в приложении)
// ---------------------------------------------------------------------------

fn json_escape(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""),
            '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"),
            c if (c as u32) < 0x20 => {}
            c => o.push(c),
        }
    }
    o
}

/// Проверяет все способы для домена, возвращает JSON-массив результатов.
/// `is_worker`: путь воркера (/apiws?dst=…), иначе kws2.<домен>/apiws.
pub async fn probe_all(domain: &str, is_worker: bool) -> String {
    let domain = domain.trim().trim_start_matches("https://").trim_start_matches("http://")
        .trim_end_matches('/').to_lowercase();
    let (host, path) = if is_worker {
        (domain.clone(), format!("/apiws?dst={}&dc=2", DC_DEFAULT_IPS.get(&2).copied().unwrap_or("149.154.167.51")))
    } else {
        (format!("kws2.{}", domain), WS_PATH.to_string())
    };
    let epoch = net_epoch();
    let scan_t0 = Instant::now();
    let (sh, st_, tested) = scan_clean_ips(&[host.clone()]).await;
    let scan_ms = scan_t0.elapsed().as_millis();
    // Для воркера проверяем способы объёмом через Telegram, а не только рукопожатием.
    let echo = is_worker;
    let mut set = tokio::task::JoinSet::new();
    let order: Vec<usize> = (0..STRATEGIES.len()).collect();
    let mut results: Vec<(usize, bool, u128, String)> = Vec::new();
    let mut next = 0;
    let mut best: Option<(usize, u128, Option<String>)> = None;
    let mut ok_ips: Vec<(usize, Option<String>)> = Vec::new();
    loop {
        while set.len() < 4 && next < order.len() {
            let idx = order[next];
            next += 1;
            let (h, p) = (host.clone(), path.clone());
            set.spawn(async move {
                let echo = echo;
                let st = &STRATEGIES[idx];
                if !applicable(st, true) {
                    return (idx, None, 0u128, None);
                }
                let t0 = Instant::now();
                if echo {
                    let (res, ip) = echo_check(idx, h).await;
                    let ms = t0.elapsed().as_millis();
                    let out = match res {
                        Echo::Ok => Ok(()),
                        Echo::Frozen(n) => Err(tr!("подключается, но данные замирают ({} КБ из {})" => "connects, but data freezes ({} KB of {})", kb(n), VOL_BYTES / 1024)),
                        Echo::NoConnect(e) => Err(e),
                        Echo::Unsupported => Err(tr!("воркер отказывает в /apiws" => "the worker refuses /apiws")),
                    };
                    return (idx, Some(out), ms, ip);
                }
                let (_, r, ip) = run_strategy(idx, h.clone(), h, p, Duration::from_secs(6)).await;
                let ms = t0.elapsed().as_millis();
                let out = match r {
                    Ok(ws) => {
                        ws.close().await;
                        Ok(())
                    }
                    Err(e) => Err(e.compact()),
                };
                (idx, Some(out), ms, ip)
            });
        }
        let Some(res) = set.join_next().await else { break };
        let Ok((idx, out, ms, ip)) = res else { continue };
        match out {
            None => {}
            Some(Ok(())) => {
                results.push((idx, true, ms, String::new()));
                ok_ips.push((idx, ip.clone()));
                // Самый быстрый из сработавших.
                if best.as_ref().map_or(true, |(_, bms, _)| ms < *bms) {
                    best = Some((idx, ms, ip));
                }
            }
            Some(Err(e)) => results.push((idx, false, ms, e)),
        }
    }
    // «Без обхода» работает — его и запоминаем, обход не нужен.
    // Предпочтение — по порядку перебора (HTTP «как в оригинале» первым), а не
    // по скорости рукопожатия: быстрое TLS-рукопожатие не значит, что медиа пойдут.
    let key = cache_key(&host);
    let preferred = probe_order(true)
        .into_iter()
        .find(|i| results.iter().any(|(r, ok, _, _)| *ok && r == i));
    if echo {
        if let Some(i) = preferred {
            let ip = ok_ips.iter().find(|(x, _)| *x == i).and_then(|(_, ip)| ip.clone());
            remember_echo_winner(epoch, &host, i, ip);
        }
    } else if let Some(_g) = same_network(epoch) {
        if let Some(i) = preferred.filter(|i| STRATEGIES[*i].ip != IpMode::CleanIp) {
            WINNERS.write().insert(key, i);
            save_winners();
        } else if let Some((i, _, ip)) = best {
            WINNERS.write().insert(key, i);
            if let Some(ip) = ip {
                *GOOD_CLEAN_IP.write() = ip;
            }
            save_winners();
        }
    }
    results.sort_by_key(|r| r.0);
    linfo!("DPI: проверка способов для {} — работают {} из {}, поиск IP: HTTP {}, HTTPS {} из {} ({} мс)" => "DPI: method check for {} - {} of {} work, IP search: HTTP {}, HTTPS {} of {} ({} ms)",
        cache_key(&host), results.iter().filter(|r| r.1).count(), results.len(), sh, st_, tested, scan_ms);
    for (i, ok, ms, err) in &results {
        linfo!("DPI:   {} «{}» — {} ({} мс)" => "DPI:   {} \"{}\" - {} ({} ms)", if *ok { "+" } else { "-" }, STRATEGIES[*i].name(),
            if *ok { tr!("работает" => "works") } else { err.clone() }, ms);
    }
    let items: Vec<String> = results
        .iter()
        .map(|(i, ok, ms, err)| {
            format!(
                "{{\"id\":\"{}\",\"title\":\"{}\",\"ok\":{},\"ms\":{},\"error\":\"{}\"}}",
                STRATEGIES[*i].id,
                json_escape(STRATEGIES[*i].name()),
                ok,
                ms,
                json_escape(err)
            )
        })
        .collect();
    let scan_item = format!(
        "{{\"id\":\"scan\",\"title\":\"{}\",\"ok\":{},\"ms\":{},\"error\":\"{}\"}}",
        json_escape(&tr!("IP Cloudflare без заморозки: HTTP {}, HTTPS {} из {}" => "Cloudflare IPs that don't freeze: HTTP {}, HTTPS {} of {}", sh, st_, tested)),
        sh + st_ > 0,
        scan_ms,
        if sh + st_ > 0 { String::new() } else { json_escape(&tr!("не найдено — провайдер режет все проверенные подсети" => "none found, the provider cuts every subnet checked")) }
    );
    let mut all = vec![scan_item];
    if is_worker {
        all.push(format!(
            "{{\"id\":\"echo\",\"title\":\"{}\",\"ok\":{},\"ms\":0,\"error\":\"{}\"}}",
            json_escape(&tr!("Каждый способ проверен объёмом {} КБ через Telegram" => "Every method was checked with {} KB through Telegram", VOL_BYTES / 1024)),
            true,
            String::new()
        ));
    }
    all.extend(items);
    format!("[{}]", all.join(","))
}

pub fn strategies_json() -> String {
    let items: Vec<String> = STRATEGIES
        .iter()
        .map(|s| format!("{{\"id\":\"{}\",\"title\":\"{}\"}}", s.id, json_escape(s.name())))
        .collect();
    format!("[{}]", items.join(","))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn key_strips_kws() {
        assert_eq!(cache_key("kws2.example.com"), "example.com");
        assert_eq!(cache_key("a.b.workers.dev"), "a.b.workers.dev");
    }
}

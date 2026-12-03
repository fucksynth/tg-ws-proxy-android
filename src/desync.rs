//! Нарезка первой исходящей порции (ClientHello / HTTP-запрос) для обхода DPI.
//! Только std — тестируется на любом хосте.

// ---------------------------------------------------------------------------
// Desync — как резать первую порцию исходящих данных
// ---------------------------------------------------------------------------

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Cut {
    /// Посередине SNI (или Host для HTTP).
    Mid,
    /// После первого байта.
    First,
    /// Мелко по всему SNI/Host.
    Many,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Desync {
    /// Разбить ClientHello на несколько TLS-записей.
    pub tls_records: bool,
    /// Отправлять части отдельными TCP-сегментами.
    pub tcp_split: bool,
    pub cut: Cut,
    /// Пауза между сегментами, мс.
    pub delay_ms: u64,
    /// Сколько байт следующей TLS-записи добавить в первый TCP-сегмент.
    /// Если записи уходят ровно по границе (или одним сегментом), ТСПУ
    /// склеивает их и читает имя; сегмент, кончающийся внутри второй
    /// записи, ему собрать не удаётся.
    pub spill: usize,
}

impl Desync {
    pub const NONE: Desync = Desync { tls_records: false, tcp_split: false, cut: Cut::Mid, delay_ms: 0, spill: 0 };

    pub fn is_none(&self) -> bool {
        !self.tls_records && !self.tcp_split
    }

    /// Превращает первую порцию данных в набор чанков для отдельной отправки.
    pub fn apply(&self, buf: &[u8]) -> Vec<Vec<u8>> {
        if self.is_none() || buf.len() < 8 {
            return vec![buf.to_vec()];
        }
        if buf[0] == 0x16 && buf.len() > 5 {
            return self.apply_tls(buf);
        }
        if buf.starts_with(b"GET ") || buf.starts_with(b"POST ") {
            return self.apply_http(buf);
        }
        vec![buf.to_vec()]
    }

    fn cut_points(&self, start: usize, len: usize, lo: usize, hi: usize) -> Vec<usize> {
        let mut pts: Vec<usize> = match self.cut {
            Cut::First => vec![lo + 1],
            Cut::Mid => {
                if len >= 2 {
                    vec![start + len / 2]
                } else {
                    vec![(lo + hi) / 2]
                }
            }
            Cut::Many => {
                if len >= 2 {
                    let mut v = vec![start];
                    let mut p = start + 3;
                    while p < start + len {
                        v.push(p);
                        p += 3;
                    }
                    v.push(start + len);
                    v
                } else {
                    vec![(lo + hi) / 2]
                }
            }
        };
        pts.retain(|p| *p > lo && *p < hi);
        pts.sort_unstable();
        pts.dedup();
        pts
    }

    fn apply_tls(&self, buf: &[u8]) -> Vec<Vec<u8>> {
        let rec_len = u16::from_be_bytes([buf[3], buf[4]]) as usize;
        let rec_end = (5 + rec_len).min(buf.len());
        let (sni_off, sni_len) = find_sni(buf).unwrap_or((5 + (rec_end - 5) / 2, 0));
        // Резать можно только внутри payload первой записи.
        let pts = self.cut_points(sni_off, sni_len, 5, rec_end);
        if pts.is_empty() {
            return vec![buf.to_vec()];
        }

        if self.tls_records {
            // Каждый кусок payload — отдельная TLS-запись с тем же заголовком.
            let mut records: Vec<Vec<u8>> = Vec::new();
            let mut prev = 5;
            for p in pts.iter().copied().chain(std::iter::once(rec_end)) {
                if p <= prev {
                    continue;
                }
                let body = &buf[prev..p];
                let mut r = Vec::with_capacity(5 + body.len());
                r.push(0x16);
                r.push(buf[1]);
                r.push(buf[2]);
                r.extend_from_slice(&(body.len() as u16).to_be_bytes());
                r.extend_from_slice(body);
                records.push(r);
                prev = p;
            }
            if let Some(last) = records.last_mut() {
                last.extend_from_slice(&buf[rec_end..]);
            }
            if self.tcp_split && self.spill > 0 && records.len() >= 2 {
                let all = records.concat();
                let first = (records[0].len() + self.spill).min(all.len() - 1);
                return vec![all[..first].to_vec(), all[first..].to_vec()];
            }
            if self.tcp_split {
                return records;
            }
            return vec![records.concat()];
        }

        // Только TCP-дробление.
        let mut out = Vec::new();
        let mut prev = 0;
        for p in pts {
            out.push(buf[prev..p].to_vec());
            prev = p;
        }
        out.push(buf[prev..].to_vec());
        out
    }

    fn apply_http(&self, buf: &[u8]) -> Vec<Vec<u8>> {
        // Ищем значение заголовка Host (без учёта регистра).
        let lower: Vec<u8> = buf.iter().map(|b| b.to_ascii_lowercase()).collect();
        let (start, len) = match find_sub(&lower, b"\r\nhost:") {
            Some(i) => {
                let mut s = i + 7;
                while s < buf.len() && buf[s] == b' ' {
                    s += 1;
                }
                let e = find_sub(&buf[s..], b"\r\n").map(|x| s + x).unwrap_or(buf.len());
                (s, e - s)
            }
            None => (buf.len() / 2, 0),
        };
        let pts = self.cut_points(start, len, 0, buf.len());
        let mut out = Vec::new();
        let mut prev = 0;
        for p in pts {
            out.push(buf[prev..p].to_vec());
            prev = p;
        }
        out.push(buf[prev..].to_vec());
        out
    }
}

fn find_sub(hay: &[u8], needle: &[u8]) -> Option<usize> {
    hay.windows(needle.len()).position(|w| w == needle)
}

fn be16(b: &[u8], p: usize) -> Option<usize> {
    Some(((*b.get(p)? as usize) << 8) | *b.get(p + 1)? as usize)
}

/// Смещение и длина имени в расширении server_name первого ClientHello.
pub fn find_sni(buf: &[u8]) -> Option<(usize, usize)> {
    if buf.len() < 9 || buf[0] != 0x16 || buf[5] != 0x01 {
        return None;
    }
    let mut p = 5 + 4 + 2 + 32;
    let sid = *buf.get(p)? as usize;
    p += 1 + sid;
    let cs = be16(buf, p)?;
    p += 2 + cs;
    let cm = *buf.get(p)? as usize;
    p += 1 + cm;
    let ext_total = be16(buf, p)?;
    p += 2;
    let end = (p + ext_total).min(buf.len());
    while p + 4 <= end {
        let t = be16(buf, p)?;
        let l = be16(buf, p + 2)?;
        let body = p + 4;
        if t == 0 {
            let nl = be16(buf, body + 3)?;
            if body + 5 + nl <= buf.len() {
                return Some((body + 5, nl));
            }
            return None;
        }
        p = body + l;
    }
    None
}


pub const D_SNI_TCP: Desync = Desync { tls_records: false, tcp_split: true, cut: Cut::Mid, delay_ms: 10, spill: 0 };
pub const D_REC: Desync = Desync { tls_records: true, tcp_split: false, cut: Cut::Mid, delay_ms: 0, spill: 0 };
pub const D_REC_TCP: Desync = Desync { tls_records: true, tcp_split: true, cut: Cut::Mid, delay_ms: 20, spill: 0 };
pub const D_FIRST: Desync = Desync { tls_records: false, tcp_split: true, cut: Cut::First, delay_ms: 20, spill: 0 };
pub const D_REC_FIRST: Desync = Desync { tls_records: true, tcp_split: true, cut: Cut::First, delay_ms: 20, spill: 0 };
pub const D_MANY: Desync = Desync { tls_records: true, tcp_split: true, cut: Cut::Many, delay_ms: 5, spill: 0 };
/// TLS-записи по SNI, первый сегмент — до 10 байт внутрь второй записи, пауза 50 мс.
pub const D_SPILL: Desync = Desync { tls_records: true, tcp_split: true, cut: Cut::Mid, delay_ms: 50, spill: 10 };
pub const D_HTTP: Desync = Desync { tls_records: false, tcp_split: true, cut: Cut::Mid, delay_ms: 20, spill: 0 };

#[cfg(test)]
mod tests {
    use super::*;

    fn fake_client_hello(sni: &str) -> Vec<u8> {
        let name = sni.as_bytes();
        let mut ext = Vec::new();
        ext.extend_from_slice(&[0x00, 0x00]);
        let sn_len = name.len() + 5;
        ext.extend_from_slice(&(sn_len as u16).to_be_bytes());
        ext.extend_from_slice(&((name.len() + 3) as u16).to_be_bytes());
        ext.push(0);
        ext.extend_from_slice(&(name.len() as u16).to_be_bytes());
        ext.extend_from_slice(name);
        let mut body = vec![0x03, 0x03];
        body.extend_from_slice(&[7u8; 32]);
        body.push(0);
        body.extend_from_slice(&[0x00, 0x02, 0x13, 0x01]);
        body.extend_from_slice(&[0x01, 0x00]);
        body.extend_from_slice(&(ext.len() as u16).to_be_bytes());
        body.extend_from_slice(&ext);
        let mut hs = vec![0x01, 0, (body.len() >> 8) as u8, body.len() as u8];
        hs.extend_from_slice(&body);
        let mut rec = vec![0x16, 0x03, 0x01];
        rec.extend_from_slice(&(hs.len() as u16).to_be_bytes());
        rec.extend_from_slice(&hs);
        rec
    }

    #[test]
    fn sni_found() {
        let ch = fake_client_hello("abc.workers.dev");
        let (o, l) = find_sni(&ch).unwrap();
        assert_eq!(&ch[o..o + l], b"abc.workers.dev");
    }

    #[test]
    fn tcp_split_preserves_bytes() {
        let ch = fake_client_hello("abc.workers.dev");
        let parts = D_SNI_TCP.apply(&ch);
        assert_eq!(parts.len(), 2);
        assert_eq!(parts.concat(), ch);
    }

    #[test]
    fn tls_records_reassemble() {
        let ch = fake_client_hello("abc.workers.dev");
        for d in [D_REC, D_REC_TCP, D_MANY, D_REC_FIRST, D_SPILL] {
            let out = d.apply(&ch).concat();
            // Собираем payload всех записей обратно.
            let mut p = 0;
            let mut payload = Vec::new();
            while p < out.len() {
                assert_eq!(out[p], 0x16);
                let l = u16::from_be_bytes([out[p + 3], out[p + 4]]) as usize;
                payload.extend_from_slice(&out[p + 5..p + 5 + l]);
                p += 5 + l;
            }
            assert_eq!(payload, ch[5..]);
        }
    }

    #[test]
    fn spill_cuts_inside_second_record() {
        let ch = fake_client_hello("abc.workers.dev");
        let parts = D_SPILL.apply(&ch);
        assert_eq!(parts.len(), 2);
        let rec1 = 5 + u16::from_be_bytes([parts[0][3], parts[0][4]]) as usize;
        assert_eq!(parts[0].len(), rec1 + 10);
        assert_eq!(parts[0][rec1], 0x16);
    }

    #[test]
    fn http_host_split() {
        let req = b"GET /apiws HTTP/1.1\r\nhOsT: AbC.workers.dev\r\nUpgrade: websocket\r\n\r\n";
        let parts = D_HTTP.apply(req);
        assert_eq!(parts.len(), 2);
        assert_eq!(parts.concat(), req.to_vec());
        assert!(!parts[0].ends_with(b"\r\n"));
    }
}

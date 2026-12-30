use serde::Serialize;
use std::{f64::consts::TAU, time::Instant};

const PREFIX: [u8; 4] = [0xaa, 0xaa, 0x7e, 0xa5];
const LIMIT: usize = 128;
const TICKS: usize = 8;

#[derive(Clone, Copy, PartialEq)]
struct Band {
    hz: [u32; 2],
    bps: u32,
    rate: u32,
}
impl Band {
    fn new(mode: i32, rate: i32) -> Option<Self> {
        let (hz, bps) = match mode {
            0 => ([1400, 2200], 25),
            1 => ([15500, 16800], 20),
            _ => return None,
        };
        if !(8000..=192000).contains(&rate) || rate as u32 <= 2 * hz[1] {
            return None;
        }
        Some(Self {
            hz,
            bps,
            rate: rate as u32,
        })
    }
}

fn payload(s: &str) -> &str {
    &s[..s.floor_char_boundary(LIMIT)]
}

pub fn crc16(data: &[u8]) -> u16 {
    let mut crc = 0xffffu16;
    for &b in data {
        crc ^= (b as u16) << 8;
        for _ in 0..8 {
            crc = if crc & 0x8000 != 0 {
                (crc << 1) ^ 0x1021
            } else {
                crc << 1
            };
        }
    }
    crc
}

fn frame(text: &str) -> Vec<u8> {
    let p = payload(text);
    if p.is_empty() {
        return vec![];
    }
    let mut out = PREFIX.to_vec();
    out.push(p.len() as u8);
    out.extend_from_slice(p.as_bytes());
    // CCITT-FALSE covers the length and payload. Sync bytes are excluded.
    out.extend_from_slice(&crc16(&out[4..]).to_be_bytes());
    out
}

#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Inspection {
    pub payload_bytes: usize,
    pub total_frame_bytes: usize,
    pub duration_sec: f64,
    pub crc16_hex: String,
    pub preamble_hex: String,
    pub payload_hex: String,
    pub truncated: bool,
}
fn hex(bytes: &[u8]) -> String {
    bytes
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(" ")
}
pub fn inspect_frame(text: &str, mode: i32) -> Inspection {
    let p = payload(text);
    let f = frame(text);
    Inspection {
        payload_bytes: p.len(),
        total_frame_bytes: f.len(),
        duration_sec: Band::new(mode, 48000).map_or(0., |b| (f.len() * 8) as f64 / b.bps as f64),
        crc16_hex: if f.is_empty() {
            String::new()
        } else {
            hex(&f[f.len() - 2..]).replace(' ', "")
        },
        preamble_hex: hex(&PREFIX),
        payload_hex: hex(p.as_bytes()),
        truncated: p.len() != text.len(),
    }
}

pub fn modulate_text(text: &str, mode: i32, rate: i32) -> Vec<f32> {
    let Some(b) = Band::new(mode, rate) else {
        return vec![];
    };
    synth(&frame(text), b, 0.)
}
fn synth(bytes: &[u8], b: Band, offset_hz: f64) -> Vec<f32> {
    let end = |bit: usize| bit * b.rate as usize / b.bps as usize;
    let n = end(bytes.len() * 8);
    let fade = b.rate as usize / 200;
    let step = b.hz.map(|f| TAU * (f as f64 + offset_hz) / b.rate as f64);
    let mut pcm = Vec::with_capacity(n);
    let mut phase = 0.0_f64;
    for bit in 0..bytes.len() * 8 {
        let tone = (bytes[bit / 8] >> (7 - bit % 8)) & 1;
        for i in pcm.len()..end(bit + 1) {
            let gain = i.min(n - 1 - i).min(fade) as f64 / fade as f64;
            pcm.push((0.85 * gain * phase.sin()) as f32);
            phase += step[tone as usize];
            if phase >= TAU {
                phase -= TAU;
            }
        }
    }
    pcm
}

#[derive(Serialize, Default, Clone, Copy, PartialEq, Debug)]
#[serde(rename_all = "UPPERCASE")]
pub enum State {
    #[default]
    Idle,
    Syncing,
    Receiving,
    Decoded,
}
#[derive(Serialize, Default, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Status {
    pub mark_energy: f64,
    pub space_energy: f64,
    pub snr_db: f64,
    pub carrier_lock: bool,
    pub state: State,
    pub rx_bytes: usize,
    pub expected_bytes: usize,
    pub decoded_text: String,
    pub crc_errors: u64,
}

#[derive(Default, Clone, Copy)]
struct Power {
    space: f64,
    mark: f64,
    total: f64,
}
impl Power {
    fn locked(self) -> bool {
        let peak = self.mark.max(self.space);
        peak > 1e-6 && peak > self.total * 0.28 && peak > self.mark.min(self.space) * 2.
    }
}

// One short Goertzel integration per tick. Adding powers incoherently
// across ticks tolerates carrier offset without long-window phase cancellation.
struct Detector {
    band: Band,
    coeff: [f64; 2],
    prev: [f64; 2],
    older: [f64; 2],
    sum_sq: f64,
    samples: u32,
    clock: u32,
    ring: [Power; TICKS],
    next: usize,
}
impl Detector {
    fn new(band: Band) -> Self {
        Self {
            band,
            coeff: band
                .hz
                .map(|f| 2. * (TAU * f as f64 / band.rate as f64).cos()),
            prev: [0.; 2],
            older: [0.; 2],
            sum_sq: 0.,
            samples: 0,
            clock: 0,
            ring: [Power::default(); TICKS],
            next: 0,
        }
    }
    fn feed(&mut self, x: f32) -> bool {
        let x = if x.is_finite() {
            x.clamp(-1., 1.) as f64
        } else {
            0.
        };
        for i in 0..2 {
            let y = x + self.coeff[i] * self.prev[i] - self.older[i];
            self.older[i] = self.prev[i];
            self.prev[i] = y;
        }
        self.sum_sq += x * x;
        self.samples += 1;
        // Rational clock avoids accumulating rounding error at e.g. 44100 Hz.
        self.clock += self.band.bps * TICKS as u32;
        if self.clock < self.band.rate {
            return false;
        }
        self.clock -= self.band.rate;
        let n = self.samples as f64;
        let energy = |i: usize| {
            let (a, b) = (self.prev[i], self.older[i]);
            (4. * (a * a + b * b - self.coeff[i] * a * b) / (n * n)).max(0.)
        };
        self.ring[self.next] = Power {
            space: energy(0),
            mark: energy(1),
            total: 2. * self.sum_sq / n,
        };
        self.next = (self.next + 1) % TICKS;
        self.samples = 0;
        self.sum_sq = 0.;
        self.prev = [0.; 2];
        self.older = [0.; 2];
        true
    }
    fn window(&self, width: usize) -> Power {
        let mut p = Power::default();
        for i in 1..=width {
            let v = self.ring[(self.next + TICKS - i) % TICKS];
            p.space += v.space;
            p.mark += v.mark;
            p.total += v.total;
        }
        let n = width as f64;
        Power {
            space: p.space / n,
            mark: p.mark / n,
            total: p.total / n,
        }
    }
}

#[derive(Default)]
struct Receiver {
    history: [u32; TICKS],
    valid: [u32; TICKS],
    countdown: usize,
    partial: u8,
    bits: u8,
    bytes: Vec<u8>,
    silence: usize,
}
impl Receiver {
    fn tick(&mut self, d: &Detector, status: &mut Status) -> Option<String> {
        let p = d.window(TICKS);
        status.mark_energy = p.mark.min(1.);
        status.space_energy = p.space.min(1.);
        status.snr_db =
            10. * ((p.mark.max(p.space) + 1e-10) / (p.mark.min(p.space) + 1e-10)).log10();
        status.carrier_lock = p.locked();
        if self.countdown == 0 {
            // Eight candidate bit clocks. Require the last preamble byte
            // and sync word, all with credible tone energy.
            let k = d.next;
            self.history[k] = (self.history[k] << 1) | u32::from(p.mark > p.space);
            self.valid[k] = (self.valid[k] << 1) | u32::from(p.locked());
            if self.history[k] & 0xffffff == 0xaa7ea5 && self.valid[k] & 0xffffff == 0xffffff {
                // First qualifying window typically ends ~2 ticks early.
                // The shorter data window then lies near the bit center.
                self.countdown = TICKS;
            }
            return None;
        }
        self.silence = if p.total < 1e-7 { self.silence + 1 } else { 0 };
        if self.silence >= TICKS * 3 {
            *self = Self::default();
            return None;
        }
        self.countdown -= 1;
        if self.countdown != 0 {
            return None;
        }
        self.countdown = TICKS;
        let mid = d.window(4);
        self.partial = (self.partial << 1) | u8::from(mid.mark > mid.space);
        self.bits += 1;
        if self.bits != 8 {
            return None;
        }
        self.bytes.push(self.partial);
        self.bits = 0;
        self.partial = 0;
        let len = self.bytes[0] as usize;
        if !(1..=LIMIT).contains(&len) {
            *self = Self::default();
            return None;
        }
        if self.bytes.len() < len + 3 {
            return None;
        }
        let bytes = std::mem::take(&mut self.bytes);
        *self = Self::default();
        if crc16(&bytes[..=len]).to_be_bytes() != bytes[len + 1..] {
            status.crc_errors = status.crc_errors.saturating_add(1);
            return None;
        }
        std::str::from_utf8(&bytes[1..=len]).ok().map(str::to_owned)
    }
}

#[derive(Default)]
pub struct Demodulator {
    detector: Option<Detector>,
    rx: Receiver,
    status: Status,
}
impl Demodulator {
    pub fn push(&mut self, pcm: &[f32], rate: i32, mode: i32) -> Status {
        let Some(b) = Band::new(mode, rate) else {
            *self = Self::default();
            return Status::default();
        };
        if self.detector.as_ref().map(|d| d.band) != Some(b) {
            *self = Self {
                detector: Some(Detector::new(b)),
                ..Self::default()
            };
        }
        let Some(d) = self.detector.as_mut() else {
            return Status::default();
        };
        let mut decoded = None;
        for &x in pcm {
            if d.feed(x) {
                if let Some(s) = self.rx.tick(d, &mut self.status) {
                    decoded = Some(s);
                }
            }
        }
        let mut out = self.status.clone();
        if let Some(s) = decoded {
            out.state = State::Decoded;
            out.rx_bytes = s.len();
            out.expected_bytes = s.len();
            out.decoded_text = s;
        } else if self.rx.countdown != 0 {
            out.state = State::Receiving;
            out.expected_bytes = self.rx.bytes.first().copied().unwrap_or(0) as usize;
            out.rx_bytes = self
                .rx
                .bytes
                .len()
                .saturating_sub(1)
                .min(out.expected_bytes);
        } else if out.carrier_lock {
            out.state = State::Syncing
        }
        out
    }
}

fn add_noise(samples: &mut [f32], level: f32) {
    let mut seed = 0x12345678u32;
    let gain = if level.is_finite() {
        level.clamp(0., 0.5)
    } else {
        0.
    };
    for s in samples {
        seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
        *s += gain * (seed as f32 / u32::MAX as f32 * 2. - 1.);
    }
}
#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Loopback {
    pub ok: bool,
    pub decoded_text: String,
    pub matched: bool,
    pub sample_count: usize,
    pub elapsed_ms: f64,
}
pub fn loopback_test(text: &str, mode: i32, rate: i32, noise: f32) -> Loopback {
    let start = Instant::now();
    let mut pcm = modulate_text(text, mode, rate);
    add_noise(&mut pcm, noise);
    let result = Demodulator::default().push(&pcm, rate, mode);
    let ok = result.state == State::Decoded;
    Loopback {
        ok,
        matched: ok && result.decoded_text == payload(text),
        decoded_text: result.decoded_text,
        sample_count: pcm.len(),
        elapsed_ms: start.elapsed().as_secs_f64() * 1000.,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn checksum_and_wire() {
        assert_eq!(crc16(b"123456789"), 0x29b1);
        let f = frame("中A");
        assert_eq!(&f[..9], &[0xaa, 0xaa, 0x7e, 0xa5, 4, 0xe4, 0xb8, 0xad, 65]);
        for i in 5..f.len() {
            for bit in 0..8 {
                let mut bad = f.clone();
                bad[i] ^= 1 << bit;
                assert_ne!(crc16(&bad[4..9]).to_be_bytes(), bad[9..]);
            }
        }
        let info = inspect_frame("中A", 0);
        assert_eq!(info.payload_hex, "E4 B8 AD 41");
        assert_eq!(info.duration_sec, 3.52);
        assert_eq!(info.crc16_hex, format!("{:04X}", crc16(&f[4..9])));
    }
    #[test]
    fn malformed_and_boundaries() {
        assert!(modulate_text("", 0, 48000).is_empty());
        assert!(!loopback_test("", 0, 48000, 0.).ok);
        for (m, r) in [(0, 0), (1, 32000), (-1, 44100), (0, i32::MAX)] {
            assert!(modulate_text("x", m, r).is_empty());
            assert_eq!(
                Demodulator::default().push(&[f32::NAN], r, m).state,
                State::Idle
            );
        }
        let bad = Demodulator::default().push(&[f32::INFINITY; 8192], 48000, 0);
        assert_eq!(bad.state, State::Idle);
        assert!(bad.snr_db.is_finite());
        for n in 125..=128 {
            let s = "a".repeat(n) + "🌞";
            let info = inspect_frame(&s, 0);
            assert_eq!(info.payload_bytes, n);
            assert!(info.truncated);
        }
        assert!(loopback_test(&("🌞".repeat(33)), 1, 48000, 0.5).matched);
    }
    #[test]
    fn arbitrary_slices() {
        let msg = "Hi! 声波🚲";
        for mode in 0..=1 {
            for rate in [44100, 48000] {
                let b = Band::new(mode, rate).unwrap();
                for k in 0..17 {
                    let offset = k * rate as usize / (17 * b.bps as usize);
                    let mut pcm = vec![0.; offset];
                    pcm.extend(synth(&frame(msg), b, [-32., 0., 32.][k % 3]));
                    add_noise(&mut pcm, 0.5);
                    let mut rx = Demodulator::default();
                    let mut pos = 0;
                    let mut messages = vec![];
                    let mut progress = false;
                    for size in [1, 1024, 2048, 7, 913, 3073].into_iter().cycle() {
                        let end = pcm.len().min(pos + size);
                        let s = rx.push(&pcm[pos..end], rate, mode);
                        progress |= s.state == State::Receiving
                            && s.expected_bytes == msg.len()
                            && s.rx_bytes > 0;
                        if s.state == State::Decoded {
                            messages.push(s.decoded_text);
                        }
                        pos = end;
                        if pos == pcm.len() {
                            break;
                        }
                    }
                    assert_eq!(messages, [msg], "mode={mode} rate={rate} offset={offset}");
                    assert!(progress);
                    assert_eq!(rx.push(&[], rate, mode).decoded_text, "");
                }
            }
        }
    }
    #[test]
    fn damaged_frame_and_recovery() {
        let mut rx = Demodulator::default();
        let mut f = frame("test");
        f[6] ^= 8;
        let s = rx.push(&synth(&f, Band::new(0, 48000).unwrap(), 0.), 48000, 0);
        assert_eq!(s.crc_errors, 1);
        assert!(s.decoded_text.is_empty());
        let s = rx.push(&modulate_text("again", 0, 48000), 48000, 0);
        assert_eq!(s.decoded_text, "again");
        assert_eq!(s.crc_errors, 1);
        assert_eq!(rx.push(&[], 44100, 0).crc_errors, 0);
        let pcm = modulate_text("partial", 0, 44100);
        assert_eq!(
            rx.push(&pcm[..pcm.len() / 2], 44100, 0).state,
            State::Receiving
        );
        assert_eq!(rx.push(&[], 44100, 1).state, State::Idle);
    }
    #[test]
    fn waveform_and_loopback() {
        for mode in 0..=1 {
            let pcm = modulate_text("Hello Rust!", mode, 48000);
            assert_eq!(pcm.len(), if mode == 0 { 276480 } else { 345600 });
            assert_eq!(pcm.first(), Some(&0.));
            assert_eq!(pcm.last(), Some(&0.));
            assert!(pcm.iter().all(|v| v.abs() <= 0.85));
            let result = loopback_test("Hello Rust!", mode, 48000, 0.5);
            assert!(result.ok && result.matched);
            assert_eq!(result.sample_count, pcm.len());
        }
    }
}

#[cfg(test)]
mod contract_tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn json_fields_and_states() {
        assert_eq!(
            json!(Status::default()),
            json!({
                "markEnergy":0.0,"spaceEnergy":0.0,"snrDb":0.0,"carrierLock":false,
                "state":"IDLE","rxBytes":0,"expectedBytes":0,"decodedText":"","crcErrors":0
            })
        );
        assert_eq!(json!(State::Syncing), "SYNCING");
        assert_eq!(json!(State::Receiving), "RECEIVING");
        assert_eq!(json!(State::Decoded), "DECODED");
        let info = inspect_frame("A", 1);
        assert_eq!(
            json!(info),
            json!({
                "payloadBytes":1,"totalFrameBytes":8,"durationSec":3.2,"crc16Hex":info.crc16_hex,
                "preambleHex":"AA AA 7E A5","payloadHex":"41","truncated":false
            })
        );
        let result = loopback_test("A", 1, 48000, 0.0);
        assert_eq!(
            json!(result),
            json!({
                "ok":true,"decodedText":"A","matched":true,"sampleCount":153600,"elapsedMs":result.elapsed_ms
            })
        );
    }

    #[test]
    fn invalid_lengths_then_single_sample_stream() {
        let mut rx = Demodulator::default();
        for len in [0, 129, 255] {
            let mut header = PREFIX.to_vec();
            header.push(len);
            let s = rx.push(&synth(&header, Band::new(0, 48000).unwrap(), 0.), 48000, 0);
            assert_eq!(s.expected_bytes, 0);
            assert_ne!(s.state, State::Receiving);
        }
        let mut messages = vec![];
        for x in modulate_text("好", 0, 48000) {
            let s = rx.push(&[x], 48000, 0);
            if s.state == State::Decoded {
                messages.push(s.decoded_text);
            }
        }
        assert_eq!(messages, ["好"]);
    }
}

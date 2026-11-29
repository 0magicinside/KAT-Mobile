//! JNI pulse-stream receive session around KAT's [`StreamLocator`] for CC1101 pulse streams
//! (Flipper Zero via `pp_bridge`), cutting clean frames out of continuous AGC noise in both
//! AM/OOK and FM/2-FSK (normal and inverted polarity).

use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

use jni::objects::{JClass, JIntArray};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use serde::Serialize;

use crate::capture::RfModulation;
use crate::protocols::{LocatedFrame, StreamLocator};
use crate::radio::LevelDuration;

/// Pulses after a frame's last one included in its emitted burst (matches desktop KAT's `RxStream`).
const TAIL_PULSES: u64 = 2;
/// How far back from a frame's completion pulse `frame_start` looks (about 3 s of dense noise).
const MAX_LOOKBACK: u64 = 20_000;
/// Maximum regular preamble pulses prepended before the shortest decodable stretch.
const MAX_PREAMBLE_EXTENSION: usize = 4_000;
/// Hard cap on one emitted burst matching KAT Mobile's capture pulse limit.
const MAX_BURST_PULSES: usize = 32_768;

#[derive(Debug, Clone, Serialize)]
pub struct PulseBurst {
    pub modulation: String,
    pub pulses: Vec<i32>,
}

/// Continuous pulse-stream decoder mirroring desktop KAT's `RxStream` in `flipper_console.rs`.
pub struct PulseStreamSession {
    rf: RfModulation,
    locators: Vec<StreamLocator>,
    since: Vec<u64>,
    pulses: VecDeque<LevelDuration>,
    first: u64,
    waiting: Vec<(u64, u64)>,
    out: Vec<PulseBurst>,
}

impl PulseStreamSession {
    pub fn new(frequency: u32, fm: bool) -> Self {
        crate::ensure_keys_loaded();
        let rf = if fm { RfModulation::FM } else { RfModulation::AM };
        let polarities: &[bool] = if fm { &[false, true] } else { &[false] };
        let locators: Vec<StreamLocator> = polarities
            .iter()
            .map(|&invert| StreamLocator::new(frequency, rf, invert, false))
            .collect();
        let count = locators.len();
        Self {
            rf,
            locators,
            since: vec![0; count],
            pulses: VecDeque::new(),
            first: 0,
            waiting: Vec::new(),
            out: Vec::new(),
        }
    }

    fn next(&self) -> u64 {
        self.first + self.pulses.len() as u64
    }

    /// Feed a batch of signed µs durations (`+dur` HIGH, `-dur` LOW, `0` break) with optional leading
    /// overrun break, returning any completed bursts.
    pub fn feed(&mut self, pulses: &[i32], overrun: bool) -> Vec<PulseBurst> {
        if overrun {
            self.brk();
        }
        for &d in pulses {
            if d == 0 || d == i32::MIN {
                self.brk();
            } else {
                let dur = d.unsigned_abs().min(60_000_000);
                self.push(LevelDuration::new(d > 0, dur));
            }
        }
        std::mem::take(&mut self.out)
    }

    /// End of stream / frequency hop: flush held frames and emit all waiting bursts.
    pub fn flush(&mut self) -> Vec<PulseBurst> {
        self.brk();
        std::mem::take(&mut self.out)
    }

    fn push(&mut self, p: LevelDuration) {
        let at = self.next();
        self.pulses.push_back(p);
        for j in 0..self.locators.len() {
            let found = self.locators[j].feed(p.level, p.duration_us);
            self.found(j, found, at);
        }
        self.emit_ready(false);
        self.forget_old();
    }

    fn brk(&mut self) {
        if let Some(at) = self.next().checked_sub(1) {
            for j in 0..self.locators.len() {
                let found = self.locators[j].flush();
                self.found(j, found, at);
            }
        }
        self.emit_ready(true);
        let next = self.next();
        self.since.iter_mut().for_each(|s| *s = next);
    }

    fn found(&mut self, j: usize, frames: Vec<LocatedFrame>, at: u64) {
        for f in frames {
            if f.unchecked {
                continue;
            }
            let start = self.frame_start(j, &f, at);
            tracing::debug!("Pulse stream: {} frame on pulses {start}..={at}", f.name);
            self.waiting.push((start, at));
            self.since[j] = at + 1;
        }
    }

    fn frame_start(&mut self, j: usize, f: &LocatedFrame, at: u64) -> u64 {
        let lo = self.since[j].max(self.first).max(at.saturating_sub(MAX_LOOKBACK));
        if lo >= at {
            return at;
        }
        let pulses: Vec<LevelDuration> = self
            .pulses
            .range((lo - self.first) as usize..=(at - self.first) as usize)
            .copied()
            .collect();
        let loc = &mut self.locators[j];
        if !loc.reads(f, &pulses) {
            return lo;
        }
        let (mut ok, mut no) = (0usize, pulses.len());
        while no - ok > 1 {
            let mid = ok + (no - ok) / 2;
            if loc.reads(f, &pulses[mid..]) {
                ok = mid;
            } else {
                no = mid;
            }
        }
        let regular = |i: usize| {
            let (a, b) = (pulses[i], pulses[i + 2]);
            a.level == b.level && a.duration_us.abs_diff(b.duration_us) <= (b.duration_us / 5).max(40)
        };
        let mut start = ok;
        while start > 0 && start + 1 < pulses.len() && ok - start < MAX_PREAMBLE_EXTENSION && regular(start - 1) {
            start -= 1;
        }
        lo + start as u64
    }

    fn emit_ready(&mut self, all: bool) {
        let next = self.next();
        let mut i = 0;
        while i < self.waiting.len() {
            let (start, end) = self.waiting[i];
            if all || end + TAIL_PULSES < next {
                self.waiting.remove(i);
                self.emit(start, (end + TAIL_PULSES).min(next.saturating_sub(1)));
            } else {
                i += 1;
            }
        }
    }

    fn emit(&mut self, start: u64, end: u64) {
        if start < self.first || start > end || end >= self.next() {
            return;
        }
        let (a, b) = ((start - self.first) as usize, (end - self.first) as usize);
        if b - a + 1 > MAX_BURST_PULSES {
            return;
        }
        let signed: Vec<i32> = self
            .pulses
            .range(a..=b)
            .map(|p| {
                let d = p.duration_us.min(i32::MAX as u32) as i32;
                if p.level { d } else { -d }
            })
            .collect();
        if signed.is_empty() {
            return;
        }
        let modulation = match self.rf {
            RfModulation::FM => "FM",
            _ => "AM",
        };
        self.out.push(PulseBurst {
            modulation: modulation.into(),
            pulses: signed,
        });
    }

    fn forget_old(&mut self) {
        if (self.pulses.len() as u64) < MAX_LOOKBACK + 8_192 {
            return;
        }
        let keep = self
            .waiting
            .iter()
            .map(|w| w.0)
            .fold(self.next().saturating_sub(MAX_LOOKBACK + 1), u64::min);
        while self.first < keep && !self.pulses.is_empty() {
            self.pulses.pop_front();
            self.first += 1;
        }
    }
}

static PULSE_SESSIONS: OnceLock<Mutex<HashMap<i64, PulseStreamSession>>> = OnceLock::new();
static NEXT_PULSE: AtomicI64 = AtomicI64::new(1);

fn pulse_sessions() -> &'static Mutex<HashMap<i64, PulseStreamSession>> {
    PULSE_SESSIONS.get_or_init(|| Mutex::new(HashMap::new()))
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativePulseRx_nativeCreate(
    mut env: JNIEnv,
    _class: JClass,
    frequency: jlong,
    fm: jboolean,
) -> jlong {
    let result = std::panic::catch_unwind(|| {
        if frequency <= 0 || frequency > u32::MAX as i64 {
            return Err("Invalid pulse RX frequency");
        }
        let mut map = pulse_sessions().lock().unwrap_or_else(|e| e.into_inner());
        if map.len() >= 16 {
            return Err("Too many pulse RX sessions");
        }
        let id = NEXT_PULSE.fetch_add(1, Ordering::Relaxed);
        map.insert(id, PulseStreamSession::new(frequency as u32, fm != 0));
        Ok(id)
    });
    match result {
        Ok(Ok(id)) => id,
        _ => {
            let _ = env.throw_new("java/lang/IllegalStateException", "KAT pulse RX initialization failed");
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativePulseRx_nativeFeed(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
    input: JIntArray,
    length: jint,
    overrun: jboolean,
    flush: jboolean,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<String, String> {
        if !(0..=65_536).contains(&length) {
            return Err("Invalid pulse batch length".into());
        }
        if env.get_array_length(&input).map_err(|e| e.to_string())? < length {
            return Err("Truncated pulse batch".into());
        }
        let mut values = vec![0i32; length as usize];
        if length > 0 {
            env.get_int_array_region(&input, 0, &mut values)
                .map_err(|e| e.to_string())?;
        }
        let mut map = pulse_sessions().lock().unwrap_or_else(|e| e.into_inner());
        let rx = map.get_mut(&id).ok_or("Pulse RX session is closed")?;
        let mut bursts = rx.feed(&values, overrun != 0);
        if flush != 0 {
            bursts.extend(rx.flush());
        }
        serde_json::to_string(&bursts).map_err(|e| e.to_string())
    }));
    match result {
        Ok(Ok(json)) => env
            .new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        _ => {
            let _ = env.throw_new("java/lang/IllegalStateException", "KAT pulse RX processing failed");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativePulseRx_nativeClose(
    _env: JNIEnv,
    _class: JClass,
    id: jlong,
) {
    pulse_sessions().lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
}

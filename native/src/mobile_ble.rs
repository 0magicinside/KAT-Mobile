//! A Flipper Zero over Bluetooth: KAT Pocket Remote (0.13 and later) streams each receiver's
//! pulses, and they go through the same stream decoders as a USB Flipper's `rx_raw`
//! ([RxStream], desktop KAT's): every protocol KAT reads, each frame cut out of the noise around
//! it. Earlier Remotes sent only 24-bit LED-style frames, so no car key ever arrived over
//! Bluetooth.
//!
//! The Remote squelches on each radio's RSSI: it sends the stretches where the signal is at or
//! above the threshold the app sets, from a few hundred pulses before it (the preamble), and a
//! break once it has been quiet for a while. Its side is
//! `companion/*/source/kat_pocket_remote/kat_stream.h`.
//!
//! A `G` reply, little-endian:
//!
//! | bytes  | |
//! |--------|---|
//! | 0..4   | `KP1G` |
//! | 4      | status: 0, or the Remote's refusal (2: that receiver is not streaming) |
//! | 5      | flags: bit 0 receiving, bit 1 an external CC1101, bit 2 the squelch is open |
//! | 6..10  | position: the words this receiver handed out before this reply |
//! | 10     | receiver: 0 the AM radio (or the only one), 1 the FM radio |
//! | 11     | n: the words that follow (at most [MAX_WORDS]) |
//! | 12..   | n words: bit 15 the level (1 HIGH); bit 14 clear: bits 0–13 the duration in µs (1–16383); bit 14 set: bits 0–13 the duration in 32 µs steps (to 524 ms; longer is sent as that). 0 is a break: pulses are missing there (the squelch closed, a buffer overran, the radio lost edges). |
//!
//! The 32 µs steps keep the long gaps some remotes are read by (CAME Atomo's 72 ms sync,
//! Security+ 1.0's 60 ms, CAME TWEE's 51 ms) within 0.2 %.

use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use jni::objects::{JByteArray, JClass, JIntArray, JString};
use jni::sys::{jboolean, jdouble, jint, jlong, jstring};
use jni::JNIEnv;
use serde::Serialize;

use crate::capture::{Capture, RfModulation};
use crate::mobile_flipper::{guarded, jstr, FlipperBurst};
use crate::radio::flipper_console::{tx_preset, RxStream};
use crate::radio::preset::TxModulation;
use crate::radio::tx::check_tx_air_time;
use crate::radio::LevelDuration;

/// The bytes before a reply's words.
pub const HEADER: usize = 12;
/// The most words one reply carries: 242 bytes, within one Bluetooth packet of the Flipper's
/// serial service (243 bytes).
pub const MAX_WORDS: usize = 115;
/// A break word.
pub const BREAK: u16 = 0;

/// A word's pulse: its level (true HIGH) and duration in µs; none for a break.
pub fn pulse_of(word: u16) -> Option<(bool, u32)> {
    let value = u32::from(word & 0x3fff);
    let us = if word & 0x4000 != 0 { value * 32 } else { value };
    (us != 0).then_some((word & 0x8000 != 0, us))
}

/// The word for a pulse of `us` µs (what the Remote sends, `kat_stream_word`).
pub fn word_of(level: bool, us: u32) -> u16 {
    let body = if us <= 0x3fff { us as u16 } else { 0x4000 | ((us + 16) / 32).min(0x3fff) as u16 };
    if level {
        0x8000 | body
    } else {
        body
    }
}

/// What one reply gave.
#[derive(Debug, Default, Serialize)]
pub struct StreamOutput {
    /// Bursts completed by this reply.
    pub bursts: Vec<FlipperBurst>,
    /// The words it carried.
    pub words: u32,
    /// The Remote's squelch was open when it sent the reply.
    pub open: bool,
    /// Words went missing before it (a reply lost on the way): the decoders restarted there.
    pub gap: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

/// One receiver's stream: its decoders, and the position the next reply should start at.
pub struct BleStream {
    receiver: u8,
    stream: RxStream,
    found: Arc<Mutex<Vec<Capture>>>,
    expected: Option<u32>,
}

impl BleStream {
    /// The stream of `receiver` (0 the AM radio or the only one, 1 the FM radio), tuned to
    /// `frequency`; `fm`: the radio demodulates 2-FSK.
    pub fn new(frequency: u32, fm: bool, receiver: u8) -> Self {
        static SESSION: AtomicU64 = AtomicU64::new(1);
        let found: Arc<Mutex<Vec<Capture>>> = Arc::default();
        let sink = Arc::clone(&found);
        let rf = if fm { RfModulation::FM } else { RfModulation::AM };
        // Frames only PSA's key search can confirm are cut out too, as over USB
        // (`mobile_flipper.rs`); the app drops them when its key search is off.
        let stream = RxStream::new(
            frequency,
            rf,
            true,
            SESSION.fetch_add(1, Ordering::Relaxed),
            Box::new(move |c| sink.lock().unwrap_or_else(|e| e.into_inner()).push(c)),
        );
        Self { receiver, stream, found, expected: None }
    }

    /// Read one `G` reply: its pulses go to the decoders, and the bursts they completed come back.
    pub fn push_reply(&mut self, reply: &[u8]) -> Result<StreamOutput, String> {
        if reply.len() < HEADER || &reply[..4] != b"KP1G" {
            return Err("not a KAT Pocket Remote pulse reply".into());
        }
        if reply[4] != 0 {
            return Err(format!("KAT Pocket Remote declined the pulse request ({})", reply[4]));
        }
        if reply[10] != self.receiver {
            return Err(format!("pulses of receiver {} where {} was asked for", reply[10], self.receiver));
        }
        let n = usize::from(reply[11]);
        if n > MAX_WORDS || reply.len() != HEADER + 2 * n {
            return Err(format!("a pulse reply of {} bytes for {n} words", reply.len()));
        }
        let position = u32::from_le_bytes([reply[6], reply[7], reply[8], reply[9]]);
        let gap = self.expected.is_some_and(|e| e != position);
        if gap {
            self.stream.brk();
        }
        self.expected = Some(position.wrapping_add(n as u32));
        for word in reply[HEADER..].chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])) {
            match pulse_of(word) {
                Some((level, us)) => self.stream.push(LevelDuration::new(level, us)),
                None => self.stream.brk(),
            }
        }
        Ok(StreamOutput { bursts: self.take(), words: n as u32, open: reply[5] & 4 != 0, gap, error: None })
    }

    /// The stream ends: the frames still waiting for the pulses after them.
    pub fn flush(&mut self) -> Vec<FlipperBurst> {
        self.stream.brk();
        self.take()
    }

    fn take(&mut self) -> Vec<FlipperBurst> {
        std::mem::take(&mut *self.found.lock().unwrap_or_else(|e| e.into_inner())).into_iter().map(FlipperBurst::of).collect()
    }
}

// ---- transmit ---------------------------------------------------------------------------------
//
// Any transmission KAT builds goes out through the Remote (0.13+, `H` reply byte 16 bit 0), not only
// the bench LED remote: `Y` packets upload its pulses (in the words above, in order), then `Z` plays
// it with the preset a USB Flipper's `.sub` would name ([tx_preset]). Each packet's payload is 100
// bytes. Receiving pauses for it and resumes.
//
// `Y`: offset (u16), total words (u16), n, 0, then n ≤ [TX_CHUNK_WORDS] words.
// `Z`: frequency (u32), total words (u16), preset (0 AM650, 1 FM238, 2 FM476, 3 the register image
// that follows), the image's length, then the image (`Custom_preset_data`: pairs, `00 00`, 8-byte
// PA table).

/// The longest transmission the Remote holds (`KAT_TX_MAX_WORDS`).
pub const TX_MAX_WORDS: usize = 8192;
/// Words in one `Y` packet.
pub const TX_CHUNK_WORDS: usize = 47;
/// The longest register image a `Z` packet carries.
pub const TX_PRESET_MAX: usize = 92;
/// A `Y` or `Z` packet's payload.
pub const PACKET: usize = 100;

/// A transmission for the Remote: the `Y` payloads in order, the `Z` payload, its time on air and
/// its pulses.
#[derive(Debug, Default, Serialize)]
pub struct BleTransmission {
    pub uploads: Vec<Vec<u8>>,
    pub play: Vec<u8>,
    pub air_us: u64,
    pub words: usize,
}

/// `pulses` (+ HIGH, − LOW, µs) at `frequency`, OOK or 2-FSK at `fsk_deviation_hz`, as the Remote
/// takes it: adjacent pulses of one level merged, as the `.sub` KAT writes for a USB Flipper.
pub fn ble_transmission(pulses: &[i32], frequency: u32, fsk_deviation_hz: Option<f64>) -> Result<BleTransmission, String> {
    let mut signal: Vec<LevelDuration> = Vec::new();
    for &p in pulses.iter().filter(|&&p| p != 0) {
        let (level, us) = (p > 0, p.unsigned_abs());
        match signal.last_mut() {
            Some(last) if last.level == level => last.duration_us = last.duration_us.saturating_add(us),
            _ => signal.push(LevelDuration::new(level, us)),
        }
    }
    if signal.is_empty() {
        return Err("nothing to transmit".into());
    }
    let air_us = check_tx_air_time(&signal).map_err(|e| format!("{e:#}"))?;
    if signal.len() > TX_MAX_WORDS {
        return Err(format!(
            "{} pulses: a Flipper on Bluetooth holds at most {TX_MAX_WORDS}. Send it with a HackRF or the Flipper on a USB cable.",
            signal.len()
        ));
    }
    let preset = tx_preset(match fsk_deviation_hz {
        Some(deviation_hz) => TxModulation::Fsk { deviation_hz },
        None => TxModulation::Ook,
    });
    let (code, image) = match preset.name.as_str() {
        "FuriHalSubGhzPresetOok650Async" => (0u8, Vec::new()),
        "FuriHalSubGhzPreset2FSKDev238Async" => (1, Vec::new()),
        "FuriHalSubGhzPreset2FSKDev476Async" => (2, Vec::new()),
        other => (3, preset.data.clone().ok_or_else(|| format!("no register image for the preset {other}"))?),
    };
    if code == 3 && !(10..=TX_PRESET_MAX).contains(&image.len()) {
        return Err(format!("a {}-byte register image does not fit a Bluetooth packet", image.len()));
    }
    let words: Vec<u16> = signal.iter().map(|p| word_of(p.level, p.duration_us)).collect();
    let total = words.len() as u16;
    let uploads = words
        .chunks(TX_CHUNK_WORDS)
        .enumerate()
        .map(|(i, chunk)| {
            let mut p = vec![0u8; PACKET];
            p[0..2].copy_from_slice(&((i * TX_CHUNK_WORDS) as u16).to_le_bytes());
            p[2..4].copy_from_slice(&total.to_le_bytes());
            p[4] = chunk.len() as u8;
            for (j, w) in chunk.iter().enumerate() {
                p[6 + 2 * j..8 + 2 * j].copy_from_slice(&w.to_le_bytes());
            }
            p
        })
        .collect();
    let mut play = vec![0u8; PACKET];
    play[0..4].copy_from_slice(&frequency.to_le_bytes());
    play[4..6].copy_from_slice(&total.to_le_bytes());
    play[6] = code;
    play[7] = image.len() as u8;
    play[8..8 + image.len()].copy_from_slice(&image);
    Ok(BleTransmission { uploads, play, air_us, words: words.len() })
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

// ---- receive presets ------------------------------------------------------------------------
//
// `C` (Remote 0.14+, `H` reply byte 16 bit 1): the preset a receiver starts with. The role (0 the
// only receiver, or Dual RX's AM one; 1 Dual RX's FM one), the preset (0 AM650, 1 FM238, 2 FM476,
// 3 the register image that follows, 4 AM270: the firmware's own tables by name, as `Z` names
// them), the image's length, the image, and at [RX_NAME_AT] the preset's name for the Flipper's
// screen. Sent before `R`, `D` or `E`; without it a receiver starts with AM650 or FM238, as 0.13's do.

/// Where a `C` payload's register image starts.
pub const RX_IMAGE: usize = 3;
/// Where a `C` payload's preset name starts, and its longest.
pub const RX_NAME_AT: usize = 94;
pub const RX_NAME_MAX: usize = 6;

/// The presets a Flipper receives with, by KAT's name: AM (OOK) ones, then FM (2-FSK) ones, the
/// default first in each. FM14K is F4's register image under doctor-firmware's name, so it is not
/// offered twice.
pub const RX_PRESETS_AM: &[&str] = &["AM650", "AM270", "AM101"];
pub const RX_PRESETS_FM: &[&str] = &["FM238", "FM476", "F4", "F3", "F2", "Honda1", "FM12K", "FM20K"];

fn rx_preset_def(name: &str) -> Result<&'static crate::radio::preset::PresetDef, String> {
    crate::radio::preset::ALL_PRESETS
        .iter()
        .copied()
        .find(|d| d.name.eq_ignore_ascii_case(name))
        .ok_or_else(|| format!("KAT has no receive preset named {name}"))
}

/// Whether the preset `name` receives 2-FSK (KAT's FM).
pub fn rx_preset_is_fm(name: &str) -> Result<bool, String> {
    Ok(rx_preset_def(name)?.modulation().is_fsk())
}

/// The `C` payload that has receiver `role` start with the preset `name` ("AM650", "F4", …).
pub fn ble_rx_preset(role: u8, name: &str) -> Result<Vec<u8>, String> {
    if role > 1 {
        return Err(format!("a Remote has receivers 0 and 1, not {role}"));
    }
    let def = rx_preset_def(name)?;
    let mut p = vec![0u8; PACKET];
    p[0] = role;
    p[1] = match def.name {
        "AM650" => 0,
        "FM238" => 1,
        "FM476" => 2,
        "AM270" => 4,
        _ => 3,
    };
    if p[1] == 3 {
        let image = def.registers;
        if !(10..=RX_NAME_AT - RX_IMAGE).contains(&image.len()) {
            return Err(format!("{}'s {}-byte register image does not fit a Bluetooth packet", def.name, image.len()));
        }
        p[2] = image.len() as u8;
        p[RX_IMAGE..RX_IMAGE + image.len()].copy_from_slice(image);
    }
    let label = def.name.as_bytes();
    let n = label.len().min(RX_NAME_MAX);
    p[RX_NAME_AT..RX_NAME_AT + n].copy_from_slice(&label[..n]);
    Ok(p)
}

/// Receiver `role`'s `C` payload for the preset `name`: `{"packet": hex, "fm": bool}`, or
/// `{"error": "…"}`.
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeBleStream_nativeRxPreset(
    mut env: JNIEnv,
    _class: JClass,
    role: jint,
    name: JString,
) -> jstring {
    let name: Result<String, String> = env.get_string(&name).map(String::from).map_err(|e| e.to_string());
    let out = name
        .and_then(|name| {
            let role = u8::try_from(role).map_err(|_| format!("no receiver {role}"))?;
            guarded(|| Ok((ble_rx_preset(role, &name)?, rx_preset_is_fm(&name)?)))
        })
        .map(|(packet, fm)| serde_json::json!({ "packet": hex(&packet), "fm": fm }))
        .unwrap_or_else(|e| serde_json::json!({ "error": e }));
    jstr(&mut env, &out.to_string())
}

/// `pulses` as the Remote's packets: `{"uploads": [hex, …], "play": hex, "air_us": n, "words": n}`,
/// or `{"error": "…"}`.
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeBleStream_nativeTransmission(
    mut env: JNIEnv,
    _class: JClass,
    pulses: JIntArray,
    frequency: jlong,
    fsk: jboolean,
    deviation_hz: jdouble,
) -> jstring {
    let pulses = (|| -> Result<Vec<i32>, String> {
        let n = env.get_array_length(&pulses).map_err(|e| e.to_string())? as usize;
        let mut out = vec![0i32; n];
        env.get_int_array_region(&pulses, 0, &mut out).map_err(|e| e.to_string())?;
        Ok(out)
    })();
    let out = pulses
        .and_then(|pulses| {
            let frequency = u32::try_from(frequency).map_err(|_| "frequency out of range".to_string())?;
            guarded(|| ble_transmission(&pulses, frequency, (fsk != 0).then_some(deviation_hz)))
        })
        .map(|t| {
            serde_json::json!({
                "uploads": t.uploads.iter().map(|u| hex(u)).collect::<Vec<_>>(),
                "play": hex(&t.play),
                "air_us": t.air_us,
                "words": t.words,
            })
        })
        .unwrap_or_else(|e| serde_json::json!({ "error": e }));
    jstr(&mut env, &out.to_string())
}

type Shared = Arc<Mutex<BleStream>>;

fn streams() -> &'static Mutex<HashMap<i64, Shared>> {
    static STREAMS: OnceLock<Mutex<HashMap<i64, Shared>>> = OnceLock::new();
    STREAMS.get_or_init(Mutex::default)
}

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);

fn stream(handle: jlong) -> Option<Shared> {
    streams().lock().unwrap_or_else(|e| e.into_inner()).get(&handle).cloned()
}

fn json(out: &StreamOutput) -> String {
    serde_json::to_string(out).unwrap_or_else(|e| format!("{{\"error\":\"{e}\",\"bursts\":[]}}"))
}

/// A receiver's stream: its handle, or 0.
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeBleStream_nativeOpen(
    _env: JNIEnv,
    _class: JClass,
    frequency: jlong,
    fm: jboolean,
    receiver: jint,
) -> jlong {
    let (Ok(frequency), Ok(receiver)) = (u32::try_from(frequency), u8::try_from(receiver)) else {
        return 0;
    };
    match guarded(|| Ok(BleStream::new(frequency, fm != 0, receiver))) {
        Ok(s) => {
            let handle = NEXT_HANDLE.fetch_add(1, Ordering::SeqCst);
            streams().lock().unwrap_or_else(|e| e.into_inner()).insert(handle, Arc::new(Mutex::new(s)));
            handle
        }
        Err(_) => 0,
    }
}

/// One `G` reply: [StreamOutput] as JSON (its `error` says why the reply was not read).
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeBleStream_nativeReply(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    reply: JByteArray,
) -> jstring {
    let out = env
        .convert_byte_array(&reply)
        .map_err(|e| e.to_string())
        .and_then(|bytes| {
            let s = stream(handle).ok_or("the Bluetooth stream is closed")?;
            guarded(|| s.lock().unwrap_or_else(|e| e.into_inner()).push_reply(&bytes))
        })
        .unwrap_or_else(|e| StreamOutput { error: Some(e), ..StreamOutput::default() });
    jstr(&mut env, &json(&out))
}

/// The stream ends: its last bursts, as JSON.
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeBleStream_nativeFlush(mut env: JNIEnv, _class: JClass, handle: jlong) -> jstring {
    let out = stream(handle)
        .ok_or_else(|| "the Bluetooth stream is closed".to_string())
        .and_then(|s| guarded(|| Ok(s.lock().unwrap_or_else(|e| e.into_inner()).flush())))
        .map(|bursts| StreamOutput { bursts, ..StreamOutput::default() })
        .unwrap_or_else(|e| StreamOutput { error: Some(e), ..StreamOutput::default() });
    jstr(&mut env, &json(&out))
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeBleStream_nativeClose(_env: JNIEnv, _class: JClass, handle: jlong) {
    let removed = streams().lock().unwrap_or_else(|e| e.into_inner()).remove(&handle);
    let _ = guarded(move || {
        drop(removed);
        Ok(())
    });
}

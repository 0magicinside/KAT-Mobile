//! Key recovery for the app — the long, user-started searches desktop KAT runs from its signal
//! menu (`app/hitag2_bf.rs`, `keeloq_bf.rs`, `jlr_bf.rs`, `faac_bf.rs`), here as background jobs the
//! app drives over JNI. One job at a time; the app starts it, polls its progress, may cancel it,
//! and takes the result when it is done.
//!
//! Each kind takes the frames of one remote (two or more presses), runs the engine KAT already has
//! in this core, and on success **saves** the key to the app's key folder ([`crate::use_config_dir`])
//! and to the live keystore, so the remote's captures decode with it when the app re-decodes them
//! from their pulses — exactly as a fresh reception would. The search runs on the GPU when the
//! device has one ([`crate::gpu`], Vulkan), else on every CPU core; the result is the same.
//!
//! The keys themselves are never returned to the app: a car key is a vehicle secret
//! (JLR), and the others are shown only as a type and the remote's serial. The app learns what was
//! recovered and re-decodes; it never sees the key bytes.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::Instant;

use serde::{Deserialize, Serialize};

use crate::protocols::hitag2_hell as hell;
use crate::protocols::keeloq_bf as klbf;
use crate::protocols::keeloq_common::{add_keeloq_key, MfKey};
use crate::protocols::{faac_slh, jlr, key_search, DecodedSignal};

// ---- request / result JSON -------------------------------------------------------------------------

/// One captured press as the app holds it: the protocol and the decoded frame (`data`, and the rest
/// of a longer frame in `extra`), hex.
#[derive(Deserialize)]
struct Frame {
    protocol: String,
    data: String,
    #[serde(default)]
    extra: Option<String>,
    bits: usize,
}

/// What the app asks to recover.
#[derive(Deserialize)]
struct Request {
    /// "hitag2" | "keeloq" | "jlr" | "faac".
    kind: String,
    /// KeeLoq learning type: "auto" (6 then 7), "6", "7" or "8". Ignored for the others.
    #[serde(default)]
    learning: Option<String>,
    /// The app's key folder, where a recovered key is saved.
    config_dir: String,
    /// The remote's serial as the app shows it (hex), for the result message. Derived where the
    /// engine knows it (KeeLoq, JLR, HiTag2); needed for FAAC's message only.
    #[serde(default)]
    serial: Option<String>,
    frames: Vec<Frame>,
}

#[derive(Serialize, Default)]
pub struct StartReply {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub id: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Serialize)]
struct Progress {
    running: bool,
    /// 0..=99 while running (a search stops at the key, on average halfway), 100 when done.
    percent: u8,
    /// "GPU", "CPU", "GPU (starting)", "CPU (GPU stalled)", … ([`engine_label`]).
    engine: String,
    /// Percent of the range the GPU reached before the CPU took over (0 when it did not).
    cpu_from: u8,
    /// Candidates searched and the whole range, for the time left (desktop's "at most … left").
    done: u64,
    total: u64,
    /// The GPU searching, once it is up ("Adreno (TM) 740 (Vulkan)"), for the progress line and a
    /// report of a GPU that closed the app.
    #[serde(skip_serializing_if = "Option::is_none")]
    gpu: Option<String>,
    /// Why the GPU failed or was set aside during this search ([`crate::gpu::last_problem`]: the
    /// phase it stalled in, a driver error, an OpenCL that could not come up), for the progress
    /// view and bug reports — a phone has no log to read (KAT-Mobile #15).
    #[serde(skip_serializing_if = "Option::is_none")]
    gpu_problem: Option<String>,
    /// How fast the CPU and the GPU were when the search timed them and went on on the CPU
    /// ([`rates_line`]).
    #[serde(skip_serializing_if = "Option::is_none")]
    rates: Option<String>,
}

/// The problems the GPU module has noted so far ([`crate::gpu::problems_noted`]).
fn gpu_problems() -> u64 {
    #[cfg(feature = "gpu")]
    {
        crate::gpu::problems_noted()
    }
    #[cfg(not(feature = "gpu"))]
    0
}

/// The GPU problems noted since `since` ([`gpu_problems`]), oldest first, as one line.
fn gpu_problem_since(since: u64) -> Option<String> {
    #[cfg(feature = "gpu")]
    {
        let problems = crate::gpu::problems_since(since);
        if !problems.is_empty() {
            return Some(problems.join(" · "));
        }
    }
    let _ = since;
    None
}

/// The GPU key searches run on, when it is up (never brings it up: the caller may be the UI thread).
fn gpu_in_use() -> Option<String> {
    #[cfg(feature = "gpu")]
    {
        crate::gpu::description_if_up()
    }
    #[cfg(not(feature = "gpu"))]
    None
}

/// What a finished search made of the remote. The app re-decodes the remote's captures from their
/// pulses when `redecode` is set, and shows `message`.
#[derive(Serialize)]
struct Finished {
    /// "found" | "not_found" | "cancelled" | "error".
    status: &'static str,
    message: String,
    /// Whether the app should re-decode the remote's captures (a key or seed was saved).
    redecode: bool,
}

// ---- the running job -------------------------------------------------------------------------------

/// The engine control of a running search, for progress and cancellation. Each engine has its own.
enum Ctl {
    Hitag2(Arc<hell::BruteForceControl>),
    Keeloq(Arc<klbf::Control>),
    Jlr(Arc<jlr::RecoverControl>),
    Faac(Arc<faac_slh::RecoverControl>),
}

impl Ctl {
    fn cancel(&self) {
        match self {
            Ctl::Hitag2(c) => c.cancel.store(true, Ordering::Relaxed),
            Ctl::Keeloq(c) => c.cancel.store(true, Ordering::Relaxed),
            Ctl::Jlr(c) => c.cancel.store(true, Ordering::Relaxed),
            Ctl::Faac(c) => c.cancel.store(true, Ordering::Relaxed),
        }
    }

    /// (candidates done, total, engine code, candidates the GPU reached before the CPU took over).
    fn progress(&self) -> (u64, u64, u8, u64) {
        match self {
            Ctl::Hitag2(c) => (
                u64::from(c.progress.load(Ordering::Relaxed)),
                u64::from(hell::SEARCH_TOTAL),
                c.engine.load(Ordering::Relaxed),
                u64::from(c.cpu_from.load(Ordering::Relaxed)),
            ),
            Ctl::Keeloq(c) => (
                c.tested.load(Ordering::Relaxed),
                c.total.load(Ordering::Relaxed).max(1),
                c.engine.load(Ordering::Relaxed),
                c.cpu_from.load(Ordering::Relaxed),
            ),
            Ctl::Jlr(c) => (c.tested.load(Ordering::Relaxed), jlr::RECOVER_TOTAL, key_search::ENGINE_CPU, 0),
            Ctl::Faac(c) => (c.tested.load(Ordering::Relaxed), faac_slh::RECOVER_TOTAL, key_search::ENGINE_CPU, 0),
        }
    }

    /// How fast the CPU and the GPU were, if the search timed them (HiTag2 and KeeLoq).
    fn rates(&self) -> key_search::Rates {
        match self {
            Ctl::Hitag2(c) => *c.rates(),
            Ctl::Keeloq(c) => *c.rates(),
            Ctl::Jlr(_) | Ctl::Faac(_) => key_search::Rates::default(),
        }
    }
}

/// A spawned search's body: it runs the engine and returns the finished result (saving the key on
/// success). Boxed so the four kinds share one job type.
type Worker = Box<dyn FnOnce() -> Finished + Send>;
/// What a `build_*` returns: the control and the worker, or a user-facing reason it cannot start.
type Built = Result<(Ctl, Worker), String>;

struct Job {
    ctl: Ctl,
    /// [`gpu_problems`] when it started: the progress shows a GPU problem noted after that.
    problems_at_start: u64,
    /// Filled by the worker thread once the search ends.
    result: Arc<Mutex<Option<Finished>>>,
    handle: Option<JoinHandle<()>>,
}

fn jobs() -> &'static Mutex<HashMap<i64, Job>> {
    static JOBS: OnceLock<Mutex<HashMap<i64, Job>>> = OnceLock::new();
    JOBS.get_or_init(|| Mutex::new(HashMap::new()))
}

static NEXT_ID: AtomicU64 = AtomicU64::new(1);

/// Whether a recovery search is running (the app shows one at a time).
fn any_running() -> bool {
    jobs()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .values()
        .any(|j| j.handle.as_ref().is_some_and(|h| !h.is_finished()))
}

// ---- building engine inputs ------------------------------------------------------------------------

fn hex(s: &str) -> Result<u64, String> {
    u64::from_str_radix(s.trim().trim_start_matches("0x"), 16).map_err(|_| format!("bad hex: {s}"))
}

impl Frame {
    fn signal(&self) -> Result<DecodedSignal, String> {
        Ok(DecodedSignal {
            serial: None,
            button: None,
            counter: None,
            crc_valid: true,
            data: hex(&self.data)?,
            data_count_bit: self.bits,
            encoder_capable: false,
            extra: self.extra.as_deref().map(hex).transpose()?,
            protocol_display_name: Some(self.protocol.clone()),
        })
    }
}

fn engine_label(engine: u8) -> String {
    match engine {
        key_search::ENGINE_GPU_STARTING => "GPU (starting)",
        key_search::ENGINE_GPU => "GPU",
        key_search::ENGINE_CPU_GPU_STALLED => "CPU (GPU stalled)",
        key_search::ENGINE_CPU_GPU_FAILED => "CPU (GPU failed)",
        key_search::ENGINE_CPU_TIMED => "CPU (timing it, then the GPU)",
        key_search::ENGINE_CPU_FASTER => "CPU (faster than the GPU)",
        _ => "CPU",
    }
    .to_string()
}

/// "Tried in a second: 171 on the CPU, 50 on the GPU", for a search that found the CPU to be the
/// faster one: a phone has no other place to say what it measured (KAT-Mobile #15).
fn rates_line(rates: key_search::Rates) -> Option<String> {
    let count = |rate: f64| match rate {
        r if r >= 1e6 => format!("{:.0} million", r / 1e6),
        r if r >= 10.0 => format!("{r:.0}"),
        r => format!("{r:.1}"),
    };
    Some(format!("Tried in a second: {} on the CPU, {} on the GPU", count(rates.cpu?), count(rates.gpu?)))
}

/// The byte order the remote's cipher takes the HiTag2 key in — the order its firmwares save it in
/// (`app/hitag2_bf.rs`): the standard one for Renault V1 / Hitag2 RKE, Fiat's for Fiat V1 / V2.
fn hitag2_saved_bytes(remote: hell::Hitag2Remote, key: u64) -> [u8; 6] {
    match remote {
        hell::Hitag2Remote::RenaultV1 | hell::Hitag2Remote::Hitag2Rke => hell::key_bytes(key),
        hell::Hitag2Remote::FiatV1 | hell::Hitag2Remote::FiatV2 | hell::Hitag2Remote::FiatV2Hardened => hell::fiat_bcm_key(key),
    }
}

// ---- starting a search -----------------------------------------------------------------------------

/// Start the recovery `request` describes; the reply carries the job id or a user-facing error.
pub fn start(request: &str) -> StartReply {
    let req: Request = match serde_json::from_str(request) {
        Ok(r) => r,
        Err(e) => return StartReply { id: None, error: Some(format!("bad request: {e}")) },
    };
    // Validate the request first (so a bad one is told why, not "already running"), then refuse a
    // second search. Building a search is cheap — it spawns no thread until past the busy check.
    let config_dir = std::path::PathBuf::from(&req.config_dir);
    let started = Instant::now();
    let (ctl, worker): (Ctl, Worker) = match req.kind.as_str() {
        "hitag2" => match build_hitag2(&req, config_dir, started) {
            Ok(v) => v,
            Err(e) => return StartReply { id: None, error: Some(e) },
        },
        "keeloq" => match build_keeloq(&req, config_dir, started) {
            Ok(v) => v,
            Err(e) => return StartReply { id: None, error: Some(e) },
        },
        "jlr" => match build_jlr(&req, config_dir, started) {
            Ok(v) => v,
            Err(e) => return StartReply { id: None, error: Some(e) },
        },
        "faac" => match build_faac(&req, config_dir, started) {
            Ok(v) => v,
            Err(e) => return StartReply { id: None, error: Some(e) },
        },
        other => return StartReply { id: None, error: Some(format!("unknown recovery: {other}")) },
    };
    if any_running() {
        return StartReply { id: None, error: Some("A key recovery is already running".into()) };
    }
    let result = Arc::new(Mutex::new(None));
    let sink = Arc::clone(&result);
    // Before the search starts, so a GPU problem it runs into counts as this search's.
    let problems_at_start = gpu_problems();
    let spawned = std::thread::Builder::new().name("kat-recover".into()).spawn(move || {
        // A search that panics ends as an error, as desktop KAT reports a failed search thread:
        // without this its result never came, and the app showed it running for good.
        let finished = std::panic::catch_unwind(std::panic::AssertUnwindSafe(worker)).unwrap_or_else(|panic| Finished {
            status: "error",
            message: format!("Key recovery failed: {}.", panic_text(panic.as_ref())),
            redecode: false,
        });
        *sink.lock().unwrap_or_else(|e| e.into_inner()) = Some(finished);
    });
    let handle = match spawned {
        Ok(handle) => handle,
        Err(e) => return StartReply { id: None, error: Some(format!("The recovery could not start: {e}")) },
    };
    let id = NEXT_ID.fetch_add(1, Ordering::Relaxed) as i64;
    let mut jobs = jobs().lock().unwrap_or_else(|e| e.into_inner());
    // A search the app stopped following (cancelled when its service could not run, its result
    // never taken) has ended by now (none runs): drop it.
    jobs.retain(|_, j| j.handle.as_ref().is_some_and(|h| !h.is_finished()));
    jobs.insert(id, Job { ctl, problems_at_start, result, handle: Some(handle) });
    StartReply { id: Some(id), error: None }
}

/// What [`fiat_v1_refit`] made of a capture.
#[derive(Serialize, Default)]
pub struct RefitReply {
    /// "refit" (a saved key re-fit at a new epoch and was saved), "none" (nothing to do), "error".
    pub status: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub message: Option<String>,
}

/// Desktop's per-tick Fiat V1 epoch re-fit (`app/hitag2_bf.rs::refit_fiat_v1_epochs`), run on
/// ingest: a key saved for a Fiat V1 remote can stop verifying because its counter has wrapped two
/// or more times since the key was saved — past the decoder's one-wrap retry. A full sweep of the
/// saved key's 2^18 epochs (~0.2 s, no search and no second press) fits it again and saves it at
/// the new epoch, so the remote's captures resolve and can send fresh codes with no "Recover key".
/// `none` for any other capture, and for a remote with no saved key the sweep returns at once (its
/// key list is empty), so an unknown remote costs nothing. The app calls this off its UI thread,
/// once per remote, and re-decodes the remote's captures on a `refit` (`KeyRecovery.autoRefit`).
pub fn fiat_v1_refit(frame_json: &str) -> RefitReply {
    let Ok(frame) = serde_json::from_str::<Frame>(frame_json) else {
        return RefitReply { status: "error", message: None };
    };
    let Ok(signal) = frame.signal() else {
        return RefitReply { status: "none", message: None };
    };
    let Ok(f1) = hell::frame_of(signal.protocol_display_name.as_deref().unwrap_or(""), &signal) else {
        return RefitReply { status: "none", message: None };
    };
    if f1.remote != hell::Hitag2Remote::FiatV1 {
        return RefitReply { status: "none", message: None };
    }
    let Some(config_dir) = crate::storage::resolve_config_dir() else {
        return RefitReply { status: "none", message: None };
    };
    match crate::protocols::fiat_v1_saved_key_any_epoch(f1.uid, f1.btn, f1.cnt as u16, f1.hop) {
        Some((key, epoch)) => {
            let saved = match crate::protocols::hitag2_keys::save_key(&config_dir, f1.uid, key, epoch) {
                Ok(path) => format!("saved in {}", path.display()),
                Err(e) => format!("not saved ({e}), usable until the app closes"),
            };
            RefitReply {
                status: "refit",
                message: Some(format!(
                    "Remote {:08X}: its saved HiTag2 key re-fit at Epoch {epoch} after a counter wrap, no search needed ({saved}); its captures can now send fresh codes.",
                    f1.uid
                )),
            }
        }
        None => RefitReply { status: "none", message: None },
    }
}

/// A panic's message, for the error a failed search reports.
fn panic_text(panic: &(dyn std::any::Any + Send)) -> String {
    panic
        .downcast_ref::<&str>()
        .map(|s| (*s).to_string())
        .or_else(|| panic.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "internal error".into())
}

fn took_label(started: Instant) -> String {
    let secs = started.elapsed().as_secs();
    match secs {
        0..=59 => format!("{secs} s"),
        60..=3599 => format!("{} min", (secs + 30) / 60),
        _ => format!("{} h {} min", secs / 3600, (secs % 3600) / 60),
    }
}

fn build_hitag2(
    req: &Request,
    config_dir: std::path::PathBuf,
    started: Instant,
) -> Built {
    let signals: Vec<DecodedSignal> = req.frames.iter().map(Frame::signal).collect::<Result<_, _>>()?;
    let read = |s: &DecodedSignal| hell::frame_of(s.protocol_display_name.as_deref().unwrap_or(""), s);
    // The capture the app shows is the first; one of the others that the search cannot use is no
    // reason to refuse it.
    let f1 = read(signals.first().ok_or("needs a capture")?).map_err(|e| format!("Recover key (HiTag2): {e}"))?;
    let others: Vec<hell::Hitag2Frame> = signals[1..].iter().filter_map(|s| read(s).ok()).collect();
    // A second press of the same remote; prefer a different button, as desktop does.
    let f2 = others
        .iter()
        .filter(|f| hell::requests_for(&f1, Some(f)).is_ok())
        .max_by_key(|f| f.btn != f1.btn)
        .copied()
        .ok_or_else(|| {
            format!(
                "needs a second press of remote {:08X}: capture it once more (any button) and try again",
                f1.uid
            )
        })?;
    let requests = hell::requests_for(&f1, Some(&f2)).map_err(|e| format!("Recover key (HiTag2): {e}"))?;
    let ctl = Arc::new(hell::BruteForceControl::default());
    let worker_ctl = Arc::clone(&ctl);
    let uid = f1.uid;
    let remote = f1.remote;
    let worker = Box::new(move || {
        // Desktop's first step for a Fiat V1 remote (`app/hitag2_bf.rs`): a key saved for it may
        // fit at an epoch two or more counter wraps on, which the decoder's one-wrap retry misses.
        // A sweep of the saved key's epochs (about 0.2 s) fits it again, with no search.
        if remote == hell::Hitag2Remote::FiatV1 {
            if let Some((key, epoch)) = crate::protocols::fiat_v1_saved_key_any_epoch(uid, f1.btn, f1.cnt as u16, f1.hop) {
                let saved = match crate::protocols::hitag2_keys::save_key(&config_dir, uid, key, epoch) {
                    Ok(path) => format!("saved in {}", path.display()),
                    Err(e) => format!("not saved ({e}), usable until the app closes"),
                };
                return Finished {
                    status: "found",
                    message: format!(
                        "Remote {uid:08X}: its saved HiTag2 key fits at Epoch {epoch} after a counter wrap, no search needed ({saved}); its captures can now send fresh codes."
                    ),
                    redecode: true,
                };
            }
        }
        hitag2_outcome(hell::recover_key_any(&requests, &worker_ctl), uid, remote, &config_dir, started)
    });
    Ok((Ctl::Hitag2(ctl), worker))
}

/// What a finished HiTag2 search made of remote `uid` (the key saved when found).
fn hitag2_outcome(
    outcome: hell::BruteForceOutcome,
    uid: u32,
    remote: hell::Hitag2Remote,
    config_dir: &std::path::Path,
    started: Instant,
) -> Finished {
    match outcome {
        hell::BruteForceOutcome::Found(found) if found.uid == uid => {
            let key = hitag2_saved_bytes(remote, found.key);
            let saved = match crate::protocols::hitag2_keys::save_key(config_dir, uid, key, 0) {
                Ok(path) => format!("saved in {}", path.display()),
                Err(e) => format!("not saved ({e}), usable until the app closes"),
            };
            let effect = match remote {
                hell::Hitag2Remote::Hitag2Rke => "now carry the recovered key (decode only)",
                hell::Hitag2Remote::FiatV2Hardened => {
                    "carry a per-session equivalent key, valid until the vehicle re-randomises its mask"
                }
                _ => "can now send fresh codes",
            };
            // Fiat V1 / Renault V1 carry a hidden high counter (the epoch); the real key is fixed, so
            // say so: only the rolling code changes, and KAT re-fits the key as the epoch advances.
            let note = match remote {
                hell::Hitag2Remote::FiatV1 | hell::Hitag2Remote::RenaultV1 => {
                    " The key is fixed — only the rolling code changes each press — and it re-fits as the counter's hidden high bits (the epoch) advance."
                }
                _ => "",
            };
            Finished {
                status: "found",
                message: format!(
                    "HiTag2 key of remote {uid:08X} recovered in {} ({saved}); its captures {effect}.{note}",
                    took_label(started)
                ),
                redecode: true,
            }
        }
        hell::BruteForceOutcome::Found(found) => Finished {
            status: "error",
            message: format!(
                "The HiTag2 key works only with the complemented UID {:08X}: the app cannot send with it.",
                found.uid
            ),
            redecode: false,
        },
        hell::BruteForceOutcome::Cancelled => {
            Finished { status: "cancelled", message: "Key recovery cancelled.".into(), redecode: false }
        }
        hell::BruteForceOutcome::NotFound => {
            // Desktop's caveats: the two frame layouts no real key has confirmed yet.
            let caveat = match remote {
                hell::Hitag2Remote::FiatV2 => " Fiat V2's counter and button layout is not confirmed against a real key.",
                hell::Hitag2Remote::FiatV2Hardened => {
                    " The hardened frame needs two presses of the same button from one mask session — capture them in one burst, before using the vehicle."
                }
                hell::Hitag2Remote::Hitag2Rke => {
                    " The Hitag2 RKE IV (counter and button, as Renault V1's) is not confirmed against a real remote."
                }
                _ => "",
            };
            Finished {
                status: "not_found",
                message: format!(
                    "No HiTag2 key fits these presses of remote {uid:08X} (searched in {}).{caveat}",
                    took_label(started)
                ),
                redecode: false,
            }
        }
    }
}

fn build_keeloq(
    req: &Request,
    config_dir: std::path::PathBuf,
    started: Instant,
) -> Built {
    let frames: Vec<klbf::Frame> =
        req.frames.iter().map(|f| Ok::<_, String>(klbf::Frame::from_data(hex(&f.data)?))).collect::<Result<_, _>>()?;
    let learnings: Vec<u32> = match req.learning.as_deref() {
        Some("6") => vec![6],
        Some("7") => vec![7],
        Some("8") => vec![8],
        _ => klbf::AUTO_TYPES.to_vec(),
    };
    klbf::check_input(&frames, &learnings).map_err(|e| format!("Recover key (KeeLoq): {e}"))?;
    let serial = frames[0].serial();
    let ctl = Arc::new(klbf::Control::default());
    let worker_ctl = Arc::clone(&ctl);
    let worker = Box::new(move || match klbf::search(&frames, &learnings, &worker_ctl) {
        // More than one key, or one that two presses alone may fit by chance: which is the remote's only
        // another press tells. Not "found": the app offers no second search for a remote it recovered.
        klbf::Outcome::Found(found) if !klbf::confirmed(&found, frames.len()) => Finished {
            status: "not_found",
            message: format!(
                "{} these presses of remote {serial:07X}, not yet for certain. Capture another press and recover again.",
                if found.len() > 1 { format!("{} KeeLoq keys fit", found.len()) } else { "A KeeLoq key fits".to_string() }
            ),
            redecode: false,
        },
        klbf::Outcome::Found(found) => {
            let best = &found[0];
            let name = format!("BF_{serial:07X}");
            add_keeloq_key(MfKey { name: name.clone(), learning: best.learning, key: best.man_key });
            let saved = match crate::keystore::append_user_key(&config_dir, &name, best.learning, best.man_key) {
                Ok(path) => format!("saved as {name} in {}", path.display()),
                Err(e) => format!("not saved ({e}), usable until the app closes"),
            };
            Finished {
                status: "found",
                message: format!(
                    "KeeLoq key of remote {serial:07X} recovered in {} (type {}): {saved}; its captures decode now.",
                    took_label(started),
                    best.learning
                ),
                redecode: true,
            }
        }
        klbf::Outcome::Cancelled => Finished { status: "cancelled", message: "Key recovery cancelled.".into(), redecode: false },
        klbf::Outcome::NotFound => Finished {
            status: "not_found",
            message: format!("No KeeLoq key found for remote {serial:07X}. It may use a learning type the search does not cover."),
            redecode: false,
        },
    });
    Ok((Ctl::Keeloq(ctl), worker))
}

fn build_jlr(
    req: &Request,
    config_dir: std::path::PathBuf,
    started: Instant,
) -> Built {
    let mut presses: Vec<(u16, [u8; 8])> = Vec::new();
    for f in &req.frames {
        let data = hex(&f.data)?;
        let extra = f.extra.as_deref().map(hex).transpose()?.ok_or("a JLR capture carries no enciphered payload")?;
        let p = (data as u16, extra.to_be_bytes());
        if !presses.contains(&p) {
            presses.push(p);
        }
    }
    if presses.len() < 2 {
        return Err("needs two presses of the same fob (different presses)".into());
    }
    let folded = presses[0].0;
    let ctl = Arc::new(jlr::RecoverControl::default());
    let worker_ctl = Arc::clone(&ctl);
    let worker = Box::new(move || {
        let keys = jlr::recover_with(&presses, &worker_ctl);
        if worker_ctl.cancel.load(Ordering::Relaxed) && keys.is_empty() {
            return Finished { status: "cancelled", message: "Key recovery cancelled.".into(), redecode: false };
        }
        match keys.as_slice() {
            [key] => {
                let name = format!("fob {folded:04X}");
                crate::protocols::keys::get_keystore_mut().add_jlr_key(name.clone(), *key);
                let saved = match crate::keystore::append_jlr_key(&config_dir, &name, key) {
                    Ok(path) => format!("saved in {}", path.display()),
                    Err(e) => format!("not saved ({e}), usable until the app closes"),
                };
                // Remember the fob by its highest-counter press, so "Send next code" is ahead of
                // every captured press.
                let mut latest: Option<jlr::Press> = None;
                for (f, payload) in &presses {
                    if let Some(p) = jlr::try_decipher(payload, *f, key) {
                        if latest.is_none_or(|b| p.counter > b.counter) {
                            latest = Some(p);
                        }
                    }
                }
                let id_txt = latest.map_or_else(|| format!("{folded:04X}"), |p| format!("{:08X}", p.id));
                if let Some(p) = latest {
                    crate::protocols::keys::get_keystore_mut().remember_jlr_fob(p.id, *key, p.counter, p.button);
                }
                Finished {
                    status: "found",
                    message: format!(
                        "JLR car key of fob {id_txt} recovered in {} ({saved}); its captures decode and send now (key not shown — vehicle secret).",
                        took_label(started)
                    ),
                    redecode: true,
                }
            }
            [] => Finished {
                status: "not_found",
                message: format!("No key fits fob {folded:04X}. This car most likely uses a full-entropy key (2016 and newer, Hitag-Pro), which can't be recovered from captures — it's only in the car module's memory. More presses won't help."),
                redecode: false,
            },
            many => Finished {
                status: "not_found",
                message: format!("{} candidate keys fit fob {folded:04X}; capture another press and try again.", many.len()),
                redecode: false,
            },
        }
    });
    Ok((Ctl::Jlr(ctl), worker))
}

fn build_faac(
    req: &Request,
    config_dir: std::path::PathBuf,
    started: Instant,
) -> Built {
    let frames: Vec<u64> = req.frames.iter().map(|f| hex(&f.data)).collect::<Result<_, _>>()?;
    if frames.len() < 3 {
        return Err("needs three or more presses of the same remote".into());
    }
    let total = frames.len();
    let min_match = (total * 80).div_ceil(100).max(2); // 80%, at least 2
    let serial = req.serial.as_deref().and_then(|s| u32::from_str_radix(s.trim().trim_start_matches("0x"), 16).ok());
    let ctl = Arc::new(faac_slh::RecoverControl::default());
    let worker_ctl = Arc::clone(&ctl);
    let worker = Box::new(move || match faac_slh::recover_seed_with(&frames, min_match, &worker_ctl) {
        Some((seed, matched)) => {
            let saved = match serial {
                Some(serial) => {
                    crate::protocols::keys::get_keystore_mut().remember_faac_slh_seed(serial, seed);
                    match crate::keystore::append_faac_slh_seed(&config_dir, serial, seed, "") {
                        Ok(path) => format!("saved in {}", path.display()),
                        Err(e) => format!("not saved ({e}), usable until the app closes"),
                    }
                }
                None => "not saved (the remote's serial was not given)".to_string(),
            };
            let serial_txt = serial.map_or_else(|| "FAAC SLH".to_string(), |s| format!("{s:07X}"));
            // Desktop's caution (`app/faac_bf.rs`): three frames can fit a wrong seed by chance.
            let confirm = if total < 4 { " With three frames a wrong seed can fit by chance: capture another press to be sure." } else { "" };
            Finished {
                status: "found",
                message: format!(
                    "FAAC SLH seed of remote {serial_txt} recovered in {} ({matched}/{total} frames match; {saved}); its captures decode and send now.{confirm}",
                    took_label(started)
                ),
                redecode: serial.is_some(),
            }
        }
        None => Finished {
            status: if worker_ctl.cancel.load(Ordering::Relaxed) { "cancelled" } else { "not_found" },
            message: if worker_ctl.cancel.load(Ordering::Relaxed) {
                "Seed recovery cancelled.".into()
            } else {
                "No FAAC SLH seed found. Capture more presses of the remote and try again.".into()
            },
            redecode: false,
        },
    });
    Ok((Ctl::Faac(ctl), worker))
}

// ---- polling, cancelling, taking the result --------------------------------------------------------

pub fn progress(id: i64) -> String {
    let guard = jobs().lock().unwrap_or_else(|e| e.into_inner());
    let Some(job) = guard.get(&id) else {
        return serde_json::to_string(&Progress {
            running: false,
            percent: 100,
            engine: "CPU".into(),
            cpu_from: 0,
            done: 0,
            total: 0,
            gpu: None,
            gpu_problem: None,
            rates: None,
        })
        .unwrap_or_default();
    };
    let running = job.result.lock().unwrap_or_else(|e| e.into_inner()).is_none();
    let (done, total, engine, cpu_from) = job.ctl.progress();
    let total = total.max(1);
    let done = done.min(total);
    let percent = if running { ((done * 100 / total) as u8).min(99) } else { 100 };
    serde_json::to_string(&Progress {
        running,
        percent,
        engine: engine_label(engine),
        cpu_from: (cpu_from.min(total) * 100 / total) as u8,
        done,
        total,
        gpu: if matches!(engine, key_search::ENGINE_GPU | key_search::ENGINE_GPU_STARTING) { gpu_in_use() } else { None },
        gpu_problem: gpu_problem_since(job.problems_at_start),
        rates: if engine == key_search::ENGINE_CPU_FASTER { rates_line(job.ctl.rates()) } else { None },
    })
    .unwrap_or_default()
}

pub fn cancel(id: i64) {
    if let Some(job) = jobs().lock().unwrap_or_else(|e| e.into_inner()).get(&id) {
        job.ctl.cancel();
    }
}

/// The result once the search has finished (and remove the job); null while it runs.
pub fn take(id: i64) -> Option<String> {
    let finished = {
        let guard = jobs().lock().unwrap_or_else(|e| e.into_inner());
        match guard.get(&id) {
            Some(job) => job.result.lock().unwrap_or_else(|e| e.into_inner()).is_some(),
            None => return None,
        }
    };
    if !finished {
        return None;
    }
    let mut job = jobs().lock().unwrap_or_else(|e| e.into_inner()).remove(&id)?;
    if let Some(handle) = job.handle.take() {
        let _ = handle.join();
    }
    let result = job.result.lock().unwrap_or_else(|e| e.into_inner()).take();
    result.and_then(|f| serde_json::to_string(&f).ok())
}

// ---- JNI -------------------------------------------------------------------------------------------

use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeStart(mut env: JNIEnv, _class: JClass, request: JString) -> jstring {
    let request: String = match env.get_string(&request) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let reply = std::panic::catch_unwind(|| start(&request))
        .unwrap_or_else(|_| StartReply { id: None, error: Some("the recovery could not start".into()) });
    let json = serde_json::to_string(&reply).unwrap_or_else(|_| "{\"error\":\"internal error\"}".into());
    env.new_string(json).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeFiatV1Refit(mut env: JNIEnv, _class: JClass, request: JString) -> jstring {
    let request: String = match env.get_string(&request) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let reply = std::panic::catch_unwind(|| fiat_v1_refit(&request))
        .unwrap_or_else(|_| RefitReply { status: "error", message: None });
    let json = serde_json::to_string(&reply).unwrap_or_else(|_| "{\"status\":\"error\"}".into());
    env.new_string(json).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

// A panic must not leave these functions: across the JNI boundary it aborts the app.

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeProgress(env: JNIEnv, _class: JClass, id: jlong) -> jstring {
    let Ok(json) = std::panic::catch_unwind(|| progress(id)) else {
        return std::ptr::null_mut();
    };
    env.new_string(json).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeCancel(_env: JNIEnv, _class: JClass, id: jlong) {
    let _ = std::panic::catch_unwind(|| cancel(id));
}

/// Keep the key searches off the GPU until the app's process ends ([`crate::gpu::give_up`]): the
/// app asks for it when its GPU closed the app during a search, or the user turned the GPU off.
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeAvoidGpu(mut env: JNIEnv, _class: JClass, why: JString) {
    let why: String = env.get_string(&why).map(Into::into).unwrap_or_default();
    #[cfg(feature = "gpu")]
    let _ = std::panic::catch_unwind(|| crate::gpu::give_up(&why));
    #[cfg(not(feature = "gpu"))]
    let _ = why;
}

/// The GPU backend the key searches use (Settings, KEY RECOVERY): 0 Auto (OpenCL first on a
/// Qualcomm Adreno, else Vulkan, and the CPU where that is faster), 1 Vulkan, 2 OpenCL
/// ([`crate::gpu::Backend`]).
#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeSetGpuBackend(_env: JNIEnv, _class: JClass, backend: jint) {
    #[cfg(feature = "gpu")]
    let _ = std::panic::catch_unwind(|| {
        crate::gpu::set_backend(match backend {
            1 => crate::gpu::Backend::Vulkan,
            2 => crate::gpu::Backend::OpenCl,
            _ => crate::gpu::Backend::Auto,
        })
    });
    #[cfg(not(feature = "gpu"))]
    let _ = backend;
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeRecover_nativeTake(env: JNIEnv, _class: JClass, id: jlong) -> jstring {
    match std::panic::catch_unwind(|| take(id)) {
        Ok(Some(json)) => env.new_string(json).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        _ => std::ptr::null_mut(),
    }
}

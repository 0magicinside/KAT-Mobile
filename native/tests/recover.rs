//! The app's key-recovery orchestration (`mobile_recover`): input validation and the
//! start -> progress -> cancel -> take lifecycle. The engines' found-correctness is covered by
//! KAT's own tests on the identical engine code; here the wiring around them is what is checked.

use kat_rx::mobile_recover::{cancel, progress, start, take};
use serde_json::json;

fn req(kind: &str, frames: serde_json::Value) -> String {
    json!({ "kind": kind, "config_dir": std::env::temp_dir().join("kat-recover-test").to_string_lossy(), "frames": frames })
        .to_string()
}

/// A KeeLoq frame's `data` (fix | hop), hex, with a given 28-bit serial and hop.
fn keeloq_frame(serial: u32, hop: u32) -> serde_json::Value {
    let data = (u64::from(serial) << 32) | u64::from(hop);
    json!({ "protocol": "KeeLoq (Unknown)", "data": format!("{data:016X}"), "bits": 64 })
}

#[test]
fn an_unknown_kind_is_refused() {
    let reply = start(&req("nonsense", json!([])));
    assert!(reply.id.is_none());
    assert!(reply.error.unwrap().contains("unknown recovery"));
}

#[test]
fn keeloq_needs_two_captures_of_one_remote() {
    // One frame: refused.
    let one = start(&req("keeloq", json!([keeloq_frame(0xABCDEF, 0x1111_1111)])));
    assert!(one.id.is_none(), "one capture must not start a search");
    assert!(one.error.as_deref().unwrap().contains("two captures"), "{:?}", one.error);

    // Two frames of different serials: refused (not the same remote).
    let mixed = start(&req(
        "keeloq",
        json!([keeloq_frame(0xABCDEF, 0x1111_1111), keeloq_frame(0x123456, 0x2222_2222)]),
    ));
    assert!(mixed.id.is_none(), "different serials must not start a search");
}

#[test]
fn faac_needs_three_presses() {
    let two = start(&req("faac", json!([
        {"protocol":"FAAC SLH","data":"0000000011111111","bits":64},
        {"protocol":"FAAC SLH","data":"0000000022222222","bits":64},
    ])));
    assert!(two.id.is_none());
    assert!(two.error.as_deref().unwrap().contains("three or more"), "{:?}", two.error);
}

#[test]
fn jlr_needs_two_distinct_presses() {
    let one = start(&req("jlr", json!([
        {"protocol":"Ford V1","data":"00000000000ABCD","extra":"1122334455667788","bits":104},
    ])));
    assert!(one.id.is_none());
    assert!(one.error.as_deref().unwrap().contains("two presses"), "{:?}", one.error);
}

/// A real search is started, reports progress, is cancelled, and ends as "cancelled" — the whole
/// lifecycle on the engine thread. The FAAC SLH seed search (2^32) checks the cancel flag as it
/// sweeps, so it stops promptly. Arbitrary distinct frames: the search is cancelled, never found.
#[test]
fn a_search_starts_reports_progress_and_cancels() {
    let frames = json!([
        {"protocol":"FAAC SLH","data":"0123456711111111","bits":64},
        {"protocol":"FAAC SLH","data":"0123456722222222","bits":64},
        {"protocol":"FAAC SLH","data":"0123456733333333","bits":64},
    ]);
    let reply = start(&req("faac", frames.clone()));
    let id = reply.id.unwrap_or_else(|| panic!("did not start: {:?}", reply.error));

    // While it runs: take() is null and progress reports it running.
    let p: serde_json::Value = serde_json::from_str(&progress(id)).unwrap();
    assert_eq!(p["running"], json!(true));
    // What the app's time left is measured from: the seeds tried of the whole 2^32.
    assert_eq!(p["total"], json!(1u64 << 32));
    assert!(p["done"].as_u64().is_some_and(|d| d < 1 << 32), "{p}");
    assert_eq!(p["engine"], json!("CPU"));
    assert!(take(id).is_none(), "a running search has no result yet");

    // A second search is refused while this one runs.
    let busy = start(&req("faac", frames));
    assert!(busy.error.as_deref().unwrap().contains("already running"));

    cancel(id);
    // It stops within a work unit or two; wait up to 30 s.
    let mut result = None;
    for _ in 0..300 {
        if let Some(r) = take(id) {
            result = Some(r);
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(100));
    }
    let result = result.expect("the cancelled search returned a result");
    let v: serde_json::Value = serde_json::from_str(&result).unwrap();
    assert_eq!(v["status"], json!("cancelled"), "{result}");

    // Once taken, the job is gone.
    assert!(take(id).is_none());
}

/// A HiTag2 search on this machine's GPU and CPU: it says which it is timing and which does the rest,
/// and how fast both are when that is the CPU (#15). The key is some minutes away, so the search is
/// cancelled. Needs a GPU, half a minute and an optimised build; on Linux, for the GPU of one driver:
/// `VK_DRIVER_FILES=/usr/share/vulkan/icd.d/intel_icd.x86_64.json cargo test --release --test recover -- --ignored --nocapture`.
#[test]
#[ignore]
fn a_search_says_which_engine_is_faster() {
    let press = |data: &str, extra: &str| json!({"protocol":"Renault V1","data":data,"extra":extra,"bits":104});
    let reply = start(&req("hitag2", json!([press("0001949606B384F7", "C00DA53E92"), press("0001949606B384FB", "50AC072211")])));
    let id = reply.id.unwrap_or_else(|| panic!("did not start: {:?}", reply.error));
    let mut engines: Vec<String> = Vec::new();
    let started = std::time::Instant::now();
    let mut last = serde_json::Value::Null;
    while started.elapsed().as_secs() < 25 {
        last = serde_json::from_str(&progress(id)).unwrap();
        let engine = last["engine"].as_str().unwrap().to_string();
        if engines.last() != Some(&engine) {
            println!("{:4.1} s  {engine}  {}", started.elapsed().as_secs_f64(), last["rates"]);
            engines.push(engine);
        }
        std::thread::sleep(std::time::Duration::from_millis(100));
    }
    cancel(id);
    while take(id).is_none() {
        std::thread::sleep(std::time::Duration::from_millis(50));
    }
    let timed = engines.iter().position(|e| e == "CPU (timing it, then the GPU)").expect("the CPU is timed first");
    let gpu = engines.iter().position(|e| e == "GPU").expect("then the GPU");
    assert!(timed < gpu, "{engines:?}");
    match engines.last().map(String::as_str) {
        Some("CPU (faster than the GPU)") => assert!(last["rates"].as_str().is_some_and(|r| r.starts_with("Tried in a second: ")), "{last}"),
        end => assert_eq!((end, &last["rates"]), (Some("GPU"), &serde_json::Value::Null)),
    }
}

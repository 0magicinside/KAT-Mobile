//! PSA in KAT Mobile's core: the key search (desktop KAT's `autobf`) and the PSA fixes of KAT
//! 1.42.1 (BF2 remotes) and 1.42.2 (fast remotes sent at their own half bit, "Send next code"
//! keeping the captured button).

use kat_rx::mobile_tx::{decode, key_search, plan, Decode, TxRequest};

mod common;
use common::PEUGEOT_208;

/// The 208's frame as KAT Mobile decodes it: PSA, waiting for the key search.
fn undecrypted() -> Decode {
    let found = decode(PEUGEOT_208, 433_920_000, true, false).unwrap();
    let psa = found.iter().find(|d| d.name == "PSA").unwrap_or_else(|| panic!("no PSA in {found:?}"));
    assert_eq!(psa.integrity, "Key search pending");
    psa.decode.clone()
}

/// The same frame once the key search found its key (searched once for every test: the search is
/// seconds of every core in a debug build).
fn recovered() -> Decode {
    static FOUND: std::sync::OnceLock<Decode> = std::sync::OnceLock::new();
    FOUND
        .get_or_init(|| {
            let r = key_search(&undecrypted()).unwrap();
            assert_eq!(r.result, "recovered", "{r:?}");
            r.decode.unwrap()
        })
        .clone()
}

#[test]
fn an_undecrypted_psa_frame_waits_for_the_key_search() {
    let d = undecrypted();
    assert!(d.key_search, "{d:?}");
    assert_eq!((d.serial, d.button, d.counter, d.encoder_capable), (None, None, None, false));
}

#[test]
fn the_key_search_finds_a_bf2_remotes_key() {
    let r = key_search(&undecrypted()).unwrap();
    assert_eq!((r.result, r.label.as_deref()), ("recovered", Some("PSA BF2")));
    let d = r.decode.unwrap();
    assert_eq!(d.protocol, "PSA");
    assert_eq!(d.serial, Some(0xAE_74FA));
    assert!(d.crc_valid && d.encoder_capable && !d.key_search && !d.unchecked, "{d:?}");
}

#[test]
fn a_decrypted_decode_needs_no_search() {
    assert_eq!(key_search(&recovered()).unwrap().result, "not_needed");
}

#[test]
fn identify_reports_only_what_the_decoders_confirm_on_their_own() {
    // The format check (identify) is as it was: no frame that only the key search can confirm.
    let found = kat_rx::identify(PEUGEOT_208, 433_920_000, true).unwrap();
    assert!(found.iter().all(|r| r.name != "PSA"), "{found:?}");
}

fn next(decode: Decode, pulses: &[i32]) -> kat_rx::mobile_tx::TxPlan {
    plan(&TxRequest {
        action: "next".into(),
        decode: Some(decode),
        pulses: pulses.to_vec(),
        frequency: 433_920_000,
        received: Some("FM".into()),
        ..TxRequest::default()
    })
    .unwrap()
}

/// Pulses of `plan` whose length is within `lo..=hi` µs.
fn within(plan: &kat_rx::mobile_tx::TxPlan, lo: u32, hi: u32) -> usize {
    plan.pulses.iter().filter(|&&p| (lo..=hi).contains(&p.unsigned_abs())).count()
}

#[test]
fn send_next_code_goes_out_at_the_remotes_own_half_bit() {
    let fast = next(recovered(), PEUGEOT_208);
    let nominal = next(recovered(), &[]);
    // The 208's ~110 µs half bit (and whole bits of twice that), framed as the remote sends it;
    // without its recording, PSA's nominal 250 µs.
    assert!(within(&fast, 95, 125) > 100 && within(&fast, 240, 260) == 0, "{:?}", &fast.pulses[..40]);
    assert!(within(&nominal, 240, 260) > 100 && within(&nominal, 95, 125) == 0, "{:?}", &nominal.pulses[..40]);
}

#[test]
fn send_next_code_keeps_the_captured_button_and_sends_the_next_counter() {
    let from = recovered();
    let plan = next(from.clone(), PEUGEOT_208);
    let sent = plan.sent.expect("a rolling code keeps the frame sent");
    assert_eq!(sent.serial, from.serial);
    // The captured button is Trunk, held (0x30): it goes out as a new press's first frame sends it
    // (0x10), not as KAT's generic command of that code, and is named as BF2 numbers it.
    assert_eq!(from.button, Some(0x30));
    let first = from.button.map(|b| b & !0x60);
    assert_eq!(sent.button, first, "the captured button, as a new press");
    assert_eq!(sent.counter, from.counter.map(|c| c.wrapping_add(1)));
    assert_eq!(plan.button, first);
    assert_eq!(plan.button_label.as_deref(), Some("Trunk"));
    // And the air carries it: sent twice with a gap (a level that goes on is one pulse on air),
    // read back, and its key found again, it is that frame.
    let mut on_air: Vec<i32> = Vec::new();
    for &v in plan.pulses.iter().chain(&[-20_000]).chain(&plan.pulses).chain(&[-20_000]) {
        match on_air.last_mut() {
            Some(last) if (*last > 0) == (v > 0) => *last += v,
            _ => on_air.push(v),
        }
    }
    let back = decode(&on_air, 433_920_000, true, false).unwrap();
    let psa = back.iter().find(|d| d.name == "PSA").unwrap_or_else(|| panic!("{back:?}"));
    let read = key_search(&psa.decode).unwrap().decode.unwrap();
    assert_eq!((read.serial, read.button, read.counter), (sent.serial, sent.button, sent.counter));
}


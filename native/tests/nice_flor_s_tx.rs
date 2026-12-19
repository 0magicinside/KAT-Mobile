//! Nice FloR-S / Nice One transmit in KAT Mobile: with KAT's embedded rainbow table, a saved
//! capture both builds its next code and replays unchanged, without recorded pulses.

use kat_rx::mobile_tx::{plan, tx_actions, Decode, TxRequest};

/// A Nice FloR-S capture decoded with KAT's embedded table (the Flipper firmware's own worked
/// example: frame 0x1C5783607F7B3 → serial 0436C682, button 1, counter 0444).
fn nice_flor_s() -> Decode {
    Decode {
        protocol: "Nice FloR-S".to_string(),
        serial: Some(0x0436_C682),
        button: Some(1),
        counter: Some(0x0444),
        crc_valid: false,
        data: "1C5783607F7B3".to_string(),
        bits: 52,
        encoder_capable: true,
        extra: None,
        key_search: false,
        unchecked: false,
    }
}

/// With the embedded Nice table a Nice FloR-S capture both builds its codes and replays a saved
/// key file: the gate actions, and Replay without recorded pulses (`TxActions::rebuilds_replay`).
#[test]
fn nice_flor_s_transmits_and_replays() {
    let d = nice_flor_s();
    let a = tx_actions(&d);
    assert!(a.encodes, "Send next code / buttons");
    assert!(a.gate, "a gate remote");
    assert!(!a.buttons.is_empty(), "the remote's own buttons");
    assert!(a.rebuilds_replay, "Replay works without recorded pulses");

    // Replay (no recorded pulses): the captured press, rebuilt at its own counter.
    let replay = plan(&TxRequest { action: "replay".to_string(), decode: Some(d.clone()), frequency: 433_920_000, ..Default::default() })
        .expect("replay plan");
    assert!(!replay.pulses.is_empty());

    // Send next code: the successor — a different frame (the counter advanced), different pulses.
    let next = plan(&TxRequest { action: "next".to_string(), decode: Some(d.clone()), frequency: 433_920_000, ..Default::default() })
        .expect("next plan");
    assert!(!next.pulses.is_empty());
    assert_ne!(replay.pulses, next.pulses, "Replay sends the captured counter, Send next code the successor");
}

/// Without the decrypted fields (a Flipper missing the asset: encoder-incapable) a Nice FloR-S
/// capture neither transmits nor rebuilds a replay — Replay then needs recorded pulses.
#[test]
fn without_the_fields_no_transmit() {
    let d = Decode { encoder_capable: false, ..nice_flor_s() };
    let a = tx_actions(&d);
    assert!(!a.encodes);
    assert!(!a.rebuilds_replay);
}

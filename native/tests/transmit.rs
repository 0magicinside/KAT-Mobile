//! The transmit side of the core (`mobile_tx`): plans, KAT's encoders, IQ, and the IQ received back
//! through the receive pipeline. Synthetic signals and KAT's "Add manually" remotes only: no
//! recording of a real remote.

use kat_rx::mobile_tx::{
    decode, embedded_keys_loaded, export_preset, manual_remotes, plan, tx_actions, tx_iq, Decode, PresetRequest, TxRequest,
};
use kat_rx::ReceiveSession;

const F433: u32 = 433_920_000;

/// A Princeton remote's press: 4 frames of 24 bits behind a long gap.
fn princeton() -> Vec<i32> {
    let mut p = vec![-11700];
    for _ in 0..4 {
        for c in "101001011001011010010110".chars() {
            p.extend(if c == '1' { [1170, -390] } else { [390, -1170] });
        }
        p.extend([390, -11700]);
    }
    p
}

fn request(action: &str, decode: Option<&Decode>, button: Option<u8>) -> TxRequest {
    TxRequest {
        action: action.into(),
        button,
        decode: decode.cloned(),
        pulses: Vec::new(),
        frequency: F433,
        received: Some("AM".into()),
        preset: None,
    }
}

/// The receiver's bursts for `iq` (8-bit IQ at 2 MS/s with the carrier 500 kHz above the LO, as the
/// HackRF sends it), behind and before some silence.
fn receive(iq: &[u8]) -> Vec<Burst> {
    let mut rx = ReceiveSession::with_offset(2_000_000, F433, 500_000.0);
    let silence = vec![0u8; 2 * 40_000];
    let mut bursts = Vec::new();
    for chunk in [&silence[..], iq, &silence[..], &silence[..], &silence[..]] {
        for block in chunk.chunks(65_536) {
            bursts.extend(rx.process(block).bursts.into_iter().map(|b| Burst { modulation: b.modulation, pulses: b.pulses }));
        }
    }
    bursts.extend(rx.flush().bursts.into_iter().map(|b| Burst { modulation: b.modulation, pulses: b.pulses }));
    bursts
}

struct Burst {
    modulation: String,
    pulses: Vec<i32>,
}

#[test]
fn the_embedded_keys_are_loaded_as_on_the_desktop() {
    assert!(embedded_keys_loaded(), "KAT's embedded keystore (Kia, VAG keys) was not loaded");
}

#[test]
fn replay_sends_the_recorded_pulses() {
    let mut req = request("replay", None, None);
    req.pulses = princeton();
    let plan = plan(&req).unwrap();
    assert_eq!(plan.pulses, princeton());
    assert!(!plan.fsk);
    assert_eq!(plan.modulation, "OOK");
    assert_eq!(plan.preset, "AM650");
    assert_eq!(plan.air_us, princeton().iter().map(|d| u64::from(d.unsigned_abs())).sum::<u64>());
    assert!(plan.sent.is_none() && plan.button.is_none());
}

/// TX Lock … Panic are named as the frame sent carries them, and one the remote has no button for is
/// refused: Honda V2 numbers Lock 2 and Unlock 4 (TX Lock was reported as Unlock), and has no Panic,
/// for which its encoder keeps the captured button (TX Panic on a captured Unlock sent an Unlock).
/// KAT's made-up Honda V2 frames (`docs/honda_v2.md`).
#[test]
fn a_car_command_is_named_as_sent_or_refused() {
    let unlock: Decode = serde_json::from_value(serde_json::json!({
        "protocol": "Honda V2", "serial": 0x4B1D2C, "button": 4, "counter": 5, "crc_valid": true,
        "data": "A285E34B1D2C0283", "bits": 81, "encoder_capable": true, "extra": "7FFF",
    }))
    .unwrap();
    for (command, name) in [(1u8, "Lock"), (2, "Unlock")] {
        let plan = plan(&request("button", Some(&unlock), Some(command))).unwrap();
        assert_eq!(plan.button_label.as_deref(), Some(name));
        let sent = plan.sent.expect("a rolling code");
        assert_eq!((sent.button, sent.counter), (Some(2 * command), Some(6)), "{name}");
    }
    let why = plan(&request("button", Some(&unlock), Some(8))).err().expect("no Panic button");
    assert!(why.contains("no Panic button of Honda V2") && why.contains("Unlock"), "{why}");
}

/// A recording of several presses is one entry in the app: it reads as the last of them, and the next
/// code comes after that one. (It read as the first: the next code was one the remote had sent already.)
#[test]
fn a_recording_of_several_presses_goes_on_from_the_last() {
    let mut newest: Decode = serde_json::from_value(serde_json::json!({
        "protocol": "Honda V2", "serial": 0x4B1D2C, "button": 4, "counter": 5, "crc_valid": true,
        "data": "A285E34B1D2C0283", "bits": 81, "encoder_capable": true, "extra": "7FFF",
    }))
    .unwrap();
    let mut recording = Vec::new();
    for command in [2u8, 2, 1] {
        let press = plan(&request("button", Some(&newest), Some(command))).unwrap();
        recording.extend(press.pulses);
        recording.push(-300_000);
        newest = press.sent.unwrap();
    }
    let read = decode(&recording, u64::from(F433), true, false).unwrap(); // Honda V2 is 2-FSK
    let d = &read.iter().find(|d| d.name == "Honda V2").expect("Honda V2 decodes").decode;
    assert_eq!((d.counter, d.button, &d.data), (Some(8), Some(2), &newest.data));
    let next = plan(&request("next", Some(d), None)).unwrap();
    assert_eq!(next.sent.unwrap().counter, Some(9));
}

#[test]
fn a_fixed_code_sends_itself_again() {
    let found = decode(&princeton(), u64::from(F433), false, false).unwrap();
    let d = &found.iter().find(|d| d.name == "Princeton").expect("Princeton decodes").decode;
    let actions = tx_actions(d);
    assert!(actions.encodes && actions.gate, "{actions:?}");
    let plan = plan(&request("next", Some(d), None)).unwrap();
    assert!(plan.sent.is_none(), "a fixed code keeps its capture");
    let again = decode(&plan.pulses, u64::from(F433), false, false).unwrap();
    let back = &again.iter().find(|d| d.name == "Princeton").expect("the transmission decodes").decode;
    assert_eq!((back.data.as_str(), back.bits), (d.data.as_str(), d.bits));
}

#[test]
fn the_car_menu_and_the_gate_menu_are_desktops() {
    let car = Decode {
        protocol: "Ford V0".into(),
        serial: Some(0x0012_3456),
        button: Some(1),
        counter: Some(5),
        crc_valid: true,
        data: "0".into(),
        bits: 80,
        encoder_capable: true,
        extra: None,
        key_search: false,
        unchecked: false,
    };
    let actions = tx_actions(&car);
    assert!(actions.encodes && !actions.gate, "{actions:?}");
    let names: Vec<&str> = actions.buttons.iter().map(|b| b.label.as_str()).collect();
    assert_eq!(names, ["Lock", "Unlock", "Trunk", "Panic"]);
    assert_eq!(actions.buttons.iter().map(|b| b.code).collect::<Vec<_>>(), [1, 2, 4, 8]);
    let locked = Decode { encoder_capable: false, ..car };
    let actions = tx_actions(&locked);
    assert!(!actions.encodes && actions.buttons.is_empty(), "no encoder without the key: {actions:?}");
    assert!(plan(&request("next", Some(&locked), None)).is_err());
}

/// Hyundai's trunk codes, from desktop KAT's core (KAT issues #11 and #12): TX Trunk from a Lock press
/// sends what the remotes send for their boot button, Kia V2's 0x9 and Kia V5's 0x5 (ProtoPirate's
/// 3 and Flipper-ARF's 0x4 before), and "Send next code" of a trunk press says Trunk ("Other" before).
#[test]
fn hyundai_remotes_send_and_name_their_trunk() {
    // A Kia V2 serial's top bit is 1, as in real remotes' (the frame's first bit sent is the sync).
    for (protocol, bits, serial, trunk) in [("Kia V2", 53, 0x8123_4567u32, 0x9u8), ("Kia V5", 67, 0x0123_4567, 0x5)] {
        let lock = Decode {
            protocol: protocol.into(),
            serial: Some(serial),
            button: Some(1),
            counter: Some(0x120),
            crc_valid: true,
            data: "0".into(),
            bits,
            encoder_capable: true,
            extra: None,
            key_search: false,
            unchecked: false,
        };
        let p = plan(&request("button", Some(&lock), Some(4))).unwrap();
        let sent = p.sent.expect("a rolling code's next frame");
        assert_eq!((p.button, sent.button, sent.serial), (Some(trunk), Some(trunk), Some(serial)), "{protocol}");
        let next = plan(&request("next", Some(&sent), None)).unwrap();
        assert_eq!((next.button, next.button_label.as_deref()), (Some(trunk), Some("Trunk")), "{protocol}");
    }
}

/// A Fiat V1 decode of a synthetic remote, as KAT's core decodes one (`data`: the 13-byte frame's
/// first 8 bytes, `extra`: its last 5): encoder-capable, as every Fiat V1 decode is.
fn fiat_v1(serial: u32, counter: u16, data: &str, extra: &str) -> Decode {
    Decode {
        protocol: "Fiat V1".into(),
        serial: Some(serial),
        button: Some(0x8),
        counter: Some(counter),
        crc_valid: true,
        data: data.into(),
        bits: 104,
        encoder_capable: true,
        extra: Some(extra.into()),
        key_search: false,
        unchecked: false,
    }
}

/// A HiTag2 remote whose key KAT does not know (desktop KAT 1.44.2): its encoder replays the
/// captured frame whatever button is asked, so it gets no car commands, only Replay (rebuilt by the
/// encoder when the app has no pulses), and its key is not known ("Recover key"). Signed with a key
/// embedded in KAT, the same remote gets the car commands, and TX Lock sends a fresh code.
#[test]
fn a_hitag2_remote_without_its_key_is_replayed_only() {
    let unknown = fiat_v1(0x5EED_0F51, 0x101, "15EED0F518407", "7AB6FBBEE7");
    let actions = tx_actions(&unknown);
    assert!(!actions.encodes && actions.buttons.is_empty() && !actions.key_known && actions.rebuilds_replay, "{actions:?}");
    for (action, button) in [("button", Some(0x01)), ("next", None)] {
        let err = plan(&request(action, Some(&unknown), button)).unwrap_err();
        assert!(err.contains("can only replay"), "{action}: {err}");
    }
    // No pulses: the encoder's rebuild, which reads back as the captured frame.
    let replay = plan(&request("replay", Some(&unknown), None)).unwrap();
    assert!(replay.sent.is_none() && replay.button.is_none());
    let heard = decode(&replay.pulses, u64::from(F433), false, false).unwrap();
    let back = &heard.iter().find(|d| d.name == "Fiat V1").expect("the replay decodes").decode;
    assert_eq!((back.data.as_str(), back.extra.as_deref()), (unknown.data.as_str(), unknown.extra.as_deref()));

    let known = fiat_v1(0x5EED_0F52, 0x101, "15EED0F528406", "4BFB62A21C");
    let actions = tx_actions(&known);
    assert!(actions.encodes && actions.key_known && !actions.rebuilds_replay, "{actions:?}");
    // Fiat V1 now lists its native buttons, so Close (0x1) — unreachable through the generic car
    // commands — is offered and named.
    assert_eq!(actions.buttons.iter().map(|b| b.label.as_str()).collect::<Vec<_>>(), ["Close", "Trunk", "Lock", "Unlock"]);
    let close = plan(&request("button", Some(&known), Some(0x1))).unwrap();
    assert_eq!(close.button_label.as_deref(), Some("Close"));
    let sent = close.sent.expect("a fresh code");
    assert_eq!((sent.serial, sent.button, sent.counter), (Some(0x5EED_0F52), Some(0x1), Some(0x102)));
    // A native Lock (0x4) signs the same way; the generic 0x01 no longer stands in for it.
    let lock = plan(&request("button", Some(&known), Some(0x4))).unwrap();
    assert_eq!(lock.sent.and_then(|s| s.button), Some(0x4));
    assert!(plan(&request("replay", Some(&known), None)).is_err(), "no pulses, and KAT builds its codes");
}

/// Every remote KAT can create with its embedded keys ("Add manually": KeeLoq manufacturers,
/// Nice, CAME, FAAC, Security+, …) sends three presses; a rolling code's counter moves on each.
#[test]
fn manual_remotes_send_their_next_codes() {
    let remotes = manual_remotes(0x1234);
    assert!(remotes.len() >= 60, "only {} remote types", remotes.len());
    let (mut rolling, mut fixed, mut failed) = (0, 0, Vec::new());
    for (id, first, frequency) in &remotes {
        let actions = tx_actions(first);
        if !actions.encodes {
            failed.push(format!("{id}: no encoder ({})", first.protocol));
            continue;
        }
        let mut d = first.clone();
        let mut counters = Vec::new();
        for press in 0..3 {
            let mut req = request("next", Some(&d), None);
            req.frequency = *frequency;
            match plan(&req) {
                Ok(p) => {
                    assert!(!p.pulses.is_empty() && p.air_us > 0, "{id}");
                    assert!(tx_iq(&p.pulses, p.fsk, p.deviation_hz).is_ok(), "{id}: IQ");
                    if let Some(sent) = p.sent {
                        assert_eq!(sent.serial, d.serial, "{id}: the serial stays");
                        counters.push(sent.counter);
                        d = sent;
                    }
                }
                Err(e) => {
                    failed.push(format!("{id} press {}: {e}", press + 1));
                    break;
                }
            }
        }
        if counters.is_empty() {
            fixed += 1;
        } else {
            rolling += 1;
            assert_eq!(counters.len(), 3, "{id}: every press advances ({counters:?})");
            assert!(counters.windows(2).all(|w| w[0] != w[1]), "{id}: counters {counters:?}");
        }
    }
    println!("{} remote types: {rolling} rolling, {fixed} fixed", remotes.len());
    assert!(failed.is_empty(), "{} failed:\n{}", failed.len(), failed.join("\n"));
    assert!(rolling >= 30, "only {rolling} rolling codes");
}

#[test]
fn ook_iq_is_received_back_as_the_remote() {
    let mut req = request("replay", None, None);
    req.pulses = princeton();
    let plan = plan(&req).unwrap();
    let iq = tx_iq(&plan.pulses, false, 0.0).unwrap();
    assert_eq!(iq.len(), 4 * plan.air_us as usize, "2 samples a µs, 2 bytes a sample");
    let bursts = receive(&iq);
    let am: Vec<_> = bursts.iter().filter(|b| b.modulation == "AM").collect();
    let heard = am.iter().find(|b| {
        kat_rx::identify_receive(&b.pulses, u64::from(F433), false).unwrap().iter().any(|r| r.name == "Princeton")
    });
    let heard = heard.unwrap_or_else(|| panic!("Princeton not received back from {} bursts", bursts.len()));
    let highs: Vec<i32> = heard.pulses.iter().copied().filter(|d| *d > 0).collect();
    let close = highs.iter().filter(|d| (**d - 390).abs() <= 24 || (**d - 1170).abs() <= 24).count();
    assert!(close * 100 / highs.len() >= 95, "timing: {highs:?}");
}

#[test]
fn fsk_iq_is_received_back_with_its_timing() {
    // 2-FSK at ±47.6 kHz (FM476), 400 µs symbols: the FM slicer sees the same pulses.
    let mut pulses = Vec::new();
    for i in 0..120 {
        pulses.push(if i % 2 == 0 { 400 } else { -400 });
    }
    let iq = tx_iq(&pulses, true, 47_607.0).unwrap();
    let bursts = receive(&iq);
    let fm = bursts.iter().find(|b| b.modulation == "FM").unwrap_or_else(|| panic!("no FM burst in {}", bursts.len()));
    let symbols: Vec<i32> = fm.pulses.iter().map(|p| p.abs()).filter(|d| *d < 3000).collect();
    assert!(symbols.len() >= 100, "{} symbols", symbols.len());
    let close = symbols.iter().filter(|d| (**d - 400).abs() <= 24).count();
    assert!(close * 100 / symbols.len() >= 95, "FSK timing: {symbols:?}");
}

#[test]
fn iq_samples_are_exact() {
    let iq = tx_iq(&[500, -500], false, 0.0).unwrap();
    assert_eq!(iq.len(), 4000);
    assert!(iq[..2000].chunks(2).all(|s| (s[0] as i8 as i32).pow(2) + (s[1] as i8 as i32).pow(2) > 100 * 100), "carrier on");
    assert!(iq[2000..].iter().all(|&b| b == 0), "carrier off: exact zeros");
    let fsk = tx_iq(&[500, -500], true, 47_607.0).unwrap();
    assert!(fsk.chunks(2).all(|s| (s[0] as i8 as i32).pow(2) + (s[1] as i8 as i32).pow(2) > 100 * 100), "2-FSK: constant envelope");
}

#[test]
fn what_is_refused() {
    assert!(plan(&request("replay", None, None)).is_err(), "nothing to replay");
    assert!(plan(&request("next", None, None)).is_err(), "nothing to encode");
    assert!(plan(&request("fly", None, None)).is_err());
    let mut long = request("replay", None, None);
    long.pulses = vec![5_000_000, -5_000_000, 1_000_000];
    assert!(plan(&long).unwrap_err().contains("10 s"));
    assert!(tx_iq(&[0, 10], false, 0.0).is_err());
    assert!(tx_iq(&[100], true, f64::NAN).is_err());
}

#[test]
fn a_desktop_fob_brings_its_decode() {
    let text = r#"{
      "version": "2.0", "format": "kat-fob",
      "signal": {"protocol": "Princeton", "frequency": 433920000, "frequency_mhz": "433.920",
        "modulation": "OOK", "encryption": "None", "data_bits": 24, "data_hex": "A5965A",
        "serial": "000A5965", "key": "A5965A", "button": 10, "button_name": "-", "counter": null,
        "crc_valid": false, "encoder_capable": true, "data_extra": "00000064000001A3"},
      "vehicle": {"make": ""},
      "capture": {"timestamp": "2026-11-26T12:00:00Z", "raw_data_hex": "A5965A", "raw_pair_count": 0}
    }"#;
    let d = kat_rx::mobile_tx::fob_decode(text).expect("decode from the .fob");
    assert_eq!((d.protocol.as_str(), d.data.as_str(), d.bits, d.encoder_capable), ("Princeton", "A5965A", 24, true));
    assert_eq!(d.extra.as_deref(), Some("64000001A3"));
}

/// The app's JSON reader takes no `null` for an object: absent fields are left out.
#[test]
fn absent_fields_are_left_out_of_the_json() {
    let mut req = request("replay", None, None);
    req.pulses = princeton();
    let json = serde_json::to_value(plan(&req).unwrap()).unwrap();
    let fields = json.as_object().unwrap();
    for absent in ["sent", "button", "button_label"] {
        assert!(!fields.contains_key(absent), "{absent} in {json}");
    }
}

/// A decode of `protocol` as the app keeps it (only the protocol matters for the preset).
fn decode_of(protocol: &str) -> Decode {
    Decode {
        protocol: protocol.into(),
        serial: None,
        button: None,
        counter: None,
        crc_valid: true,
        data: "0".into(),
        bits: 64,
        encoder_capable: false,
        extra: None,
        key_search: false,
        unchecked: false,
    }
}

const OOK650: &str = "Preset: FuriHalSubGhzPresetOok650Async";
const HONDA1: &str = "Preset: FuriHalSubGhzPresetCustom\nCustom_preset_module: CC1101\nCustom_preset_data: 02 0D 0B 06 08 32 07 04 14 00 13 02 12 04 11 36 10 69 15 32 18 18 19 16 1D 91 1C 00 1B 07 20 FB 22 10 21 56 00 00 C0 00 00 00 00 00 00 00";

/// An FM-only protocol (Ford V1: F4, Kia V5: FM476) received through the AM path — a Flipper's
/// OOK `rx_raw` — or recorded with an OOK preset goes out 2-FSK, as the car's receiver hears it.
#[test]
fn an_fm_only_protocol_never_goes_out_ook() {
    let mut req = request("replay", Some(&decode_of("Ford V1")), None);
    req.pulses = princeton();
    let p = plan(&req).unwrap();
    assert!(p.fsk, "{p:?}");
    assert_eq!(p.preset, "F4");
    req.preset = Some(OOK650.into());
    let p = plan(&req).unwrap();
    assert!(p.fsk && p.preset == "F4", "an OOK recording of it too: {p:?}");
    // An AM/FM protocol keeps the path's (or the file's) OOK, and an AM one stays OOK.
    let mut am = request("replay", Some(&decode_of("Fiat V1")), None);
    am.pulses = princeton();
    assert!(!plan(&am).unwrap().fsk);
    am.decode = Some(decode_of("Princeton"));
    assert!(!plan(&am).unwrap().fsk);
}

/// The capture's own preset is sent as desktop KAT sends it: an imported Honda1 file keeps ±15.87 kHz.
#[test]
fn an_imported_files_own_preset_is_sent() {
    let mut req = request("replay", Some(&decode_of("Honda Static")), None);
    req.pulses = princeton();
    req.received = Some("FM".into());
    req.preset = Some(HONDA1.into());
    let p = plan(&req).unwrap();
    assert_eq!(p.preset, "Honda1");
    assert!((p.deviation_hz - 15869.14).abs() < 0.01, "{p:?}");
}

/// The preset the app's `.sub` / `.fob` export writes ([export_preset]).
#[test]
fn exports_write_the_preset_kat_sends_never_ook_for_an_fm_protocol() {
    let ask = |preset: Option<&str>, protocol: Option<&str>, received: Option<&str>| {
        export_preset(&PresetRequest {
            preset: preset.map(str::to_string),
            protocol: protocol.map(str::to_string),
            received: received.map(str::to_string),
        })
    };
    // A Flipper's AM reception of an FM-only remote (Kia V5) is written FM476, not OOK650.
    let r = ask(None, Some("Kia V5"), Some("AM"));
    assert_eq!((r.lines.as_str(), r.label.as_str(), r.rf.as_deref()), ("Preset: FuriHalSubGhzPreset2FSKDev476Async", "FM476", Some("FM")));
    // ... and so is one recorded with OOK650.
    assert_eq!(ask(Some(OOK650), Some("Kia V5"), None).label, "FM476");
    // A custom 2-FSK preset of its own is written back verbatim (registers and all).
    let r = ask(Some(HONDA1), Some("Honda Static"), Some("FM"));
    assert_eq!((r.lines.as_str(), r.rf.as_deref()), (HONDA1, Some("FM")));
    // A protocol with OOK remotes keeps the OOK it was received with; FM goes out FSK.
    assert_eq!(ask(None, Some("Fiat V1"), Some("AM")).lines, OOK650);
    assert_eq!(ask(None, Some("Fiat V1"), Some("FM")).label, "FM476");
    assert_eq!(ask(Some(OOK650), Some("Princeton"), None).lines, OOK650);
    // FM-only Ford V1 without a preset: its own F4, as custom registers any firmware loads.
    let r = ask(None, Some("Ford V1"), Some("FM"));
    assert!(r.lines.starts_with("Preset: FuriHalSubGhzPresetCustom\nCustom_preset_module: CC1101\nCustom_preset_data: "), "{r:?}");
    assert_eq!(r.label, "F4");
    // AM/FM protocols whose recordings are all FSK put it first: Mazda V2, Audi V3.
    assert_eq!(ask(None, Some("Mazda V2"), None).label, "FM476");
    assert_eq!(ask(None, Some("Audi V3"), None).label, "FM476");
    // Unknown signal: by its path.
    assert_eq!(ask(None, None, Some("FM")).label, "FM476");
    assert_eq!(ask(None, None, Some("AM")).lines, OOK650);
}

/// JLR V2 (2023 Land Rover Defender): a car remote whose next code is pure arithmetic — no key, no
/// secret. It uses KAT's generic car commands, so the Mobile TX layer offers Lock/Unlock/Trunk and
/// builds the next counter; a read-only "release" frame is replay-only.
#[test]
fn a_jlr_v2_defender_remote_builds_its_next_code() {
    // A Lock press of a (made-up) key 8A31C6E5 at press 12488 — the example in docs/jlr_v2.md.
    let lock = Decode {
        protocol: "JLR V2".into(),
        serial: Some(0x8A31_C6E5),
        button: Some(0x01),
        counter: Some(12_488),
        crc_valid: true,
        data: "8B35A7758A31C6E5".into(),
        bits: 144,
        encoder_capable: true,
        extra: Some("27404CD4D2E3".into()),
        key_search: false,
        unchecked: false,
    };
    let actions = tx_actions(&lock);
    assert!(actions.encodes && !actions.rebuilds_replay, "{actions:?}");
    // Generic car commands (not a native-button picker): Lock/Unlock/Trunk/Panic.
    assert_eq!(actions.buttons.iter().map(|b| b.label.as_str()).collect::<Vec<_>>(), ["Lock", "Unlock", "Trunk", "Panic"]);
    // Build Unlock: the counter advances one press and the sent frame reads back as Unlock.
    let sent = plan(&request("button", Some(&lock), Some(0x02))).unwrap();
    assert_eq!(sent.button_label.as_deref(), Some("Unlock"));
    let heard = decode(&sent.pulses, u64::from(F433), true, false).unwrap();
    let back = &heard.iter().find(|d| d.name == "JLR V2").expect("the built code decodes").decode;
    assert_eq!((back.serial, back.button, back.counter), (Some(0x8A31_C6E5), Some(0x02), Some(12_489)));
    // "Send next code" keeps the captured button (Lock) and still advances.
    let next = plan(&request("next", Some(&lock), None)).unwrap();
    let heard = decode(&next.pulses, u64::from(F433), true, false).unwrap();
    let back = &heard.iter().find(|d| d.name == "JLR V2").expect("decodes").decode;
    assert_eq!((back.button, back.counter), (Some(0x01), Some(12_489)));
    // A release frame (button 0) is read-only: Mobile offers replay only, not a built code.
    let release = Decode { button: Some(0), encoder_capable: false, ..lock.clone() };
    assert!(!tx_actions(&release).encodes, "a release frame is not encodable");
}

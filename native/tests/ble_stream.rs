//! A Flipper Zero over Bluetooth (`mobile_ble.rs`): KAT Pocket Remote's pulse replies, built here as
//! the companion builds them (`kat_stream.h`: 16-bit words, durations over 16383 µs in 32 µs steps,
//! a break word where the squelch closed), read by the same stream decoders as a USB Flipper. Every
//! remote KAT can create must read over Bluetooth as it reads from its own pulses.

use kat_rx::mobile_ble::{
    ble_rx_preset, ble_transmission, pulse_of, rx_preset_is_fm, word_of, BleStream, BleTransmission, HEADER, MAX_WORDS, PACKET,
    RX_IMAGE, RX_NAME_AT, RX_PRESETS_AM, RX_PRESETS_FM, TX_CHUNK_WORDS, TX_MAX_WORDS, TX_PRESET_MAX,
};
use kat_rx::mobile_flipper::FlipperBurst;
use kat_rx::mobile_tx::{manual_remotes, plan, TxRequest};

const F433: u32 = 433_920_000;

mod common;

/// A Princeton press (24 bits, 390/1170 µs, sent four times).
fn princeton() -> Vec<i32> {
    let mut p = Vec::new();
    for _ in 0..4 {
        for c in "101001011001011010010110".chars() {
            p.extend(if c == '1' { [1170, -390] } else { [390, -1170] });
        }
        p.extend([390, -11_700]);
    }
    p
}

/// Noise as a CC1101 gives it between transmissions: short, irregular pulses.
fn noise(n: usize, seed: &mut u64, level: &mut bool) -> Vec<i32> {
    (0..n)
        .map(|_| {
            *seed ^= *seed << 13;
            *seed ^= *seed >> 7;
            *seed ^= *seed << 17;
            *level = !*level;
            let d = 15 + (*seed % 240) as i32;
            if *level {
                d
            } else {
                -d
            }
        })
        .collect()
}

/// The companion's word for a pulse (`kat_stream_word`).
fn word(pulse: i32) -> u16 {
    word_of(pulse > 0, pulse.unsigned_abs())
}

/// The words the companion's host test (`kat_stream_test.c`) checks too.
#[test]
fn words_carry_short_pulses_exactly_and_long_gaps_in_32_us_steps() {
    assert_eq!(word_of(true, 500), 0x81F4);
    assert_eq!(word_of(false, 500), 0x01F4);
    assert_eq!(word_of(true, 16_383), 0xBFFF);
    assert_eq!(word_of(false, 16_384), 0x4200);
    assert_eq!(word_of(false, 72_000), 0x4000 | 2250);
    assert_eq!(word_of(true, 59_500), 0xC000 | 1859);
    assert_eq!(word_of(false, 10_000_000), 0x7FFF, "524 ms at most");
    assert_eq!(pulse_of(0x81F4), Some((true, 500)));
    assert_eq!(pulse_of(0x4000 | 2250), Some((false, 72_000)));
    assert_eq!(pulse_of(0), None, "a break");
    for us in [1u32, 15, 390, 1170, 11_700, 16_383, 16_384, 18_000, 51_000, 72_000, 500_000] {
        let (level, back) = pulse_of(word_of(true, us)).unwrap();
        assert!(level && back.abs_diff(us) <= 16, "{us} µs came back as {back}");
    }
}

/// What the squelch sends for a transmission: the noise before it (the pre-roll), the
/// transmission, the noise while the RSSI falls, then a break.
fn squelched(press: &[i32], seed: &mut u64) -> Vec<u16> {
    let mut level = false;
    let mut pulses = noise(400, seed, &mut level);
    if level == (press[0] > 0) {
        pulses.push(if level { -180 } else { 180 });
    }
    pulses.extend_from_slice(press);
    level = press[press.len() - 1] > 0;
    pulses.extend(noise(60, seed, &mut level));
    let mut words: Vec<u16> = pulses.into_iter().map(word).collect();
    words.push(0);
    words
}

/// `words` as the Remote's replies for `receiver`, `per` words each, from `position`.
fn replies(words: &[u16], receiver: u8, per: usize, position: &mut u32) -> Vec<Vec<u8>> {
    words
        .chunks(per)
        .map(|chunk| {
            let mut r = vec![b'K', b'P', b'1', b'G', 0, 0x05];
            r.extend(position.to_le_bytes());
            r.push(receiver);
            r.push(chunk.len() as u8);
            for w in chunk {
                r.extend(w.to_le_bytes());
            }
            *position = position.wrapping_add(chunk.len() as u32);
            r
        })
        .collect()
}

fn receive(stream: &mut BleStream, replies: &[Vec<u8>]) -> Vec<FlipperBurst> {
    let mut bursts = Vec::new();
    for r in replies {
        let out = stream.push_reply(r).expect("a valid reply");
        assert!(!out.gap);
        bursts.extend(out.bursts);
    }
    bursts.extend(stream.flush());
    bursts
}

fn names(pulses: &[i32], fm: bool) -> Vec<String> {
    kat_rx::identify_receive(pulses, u64::from(F433), fm).unwrap().into_iter().map(|r| r.name).collect()
}

#[test]
fn a_press_streamed_over_bluetooth_is_read() {
    let mut seed = 0x5851_F42D_4C95_7F2Du64;
    let words = squelched(&princeton(), &mut seed);
    let mut stream = BleStream::new(F433, false, 0);
    let bursts = receive(&mut stream, &replies(&words, 0, MAX_WORDS, &mut 0));
    let read: Vec<&FlipperBurst> = bursts.iter().filter(|b| names(&b.pulses, false).contains(&"Princeton".to_string())).collect();
    assert!(!read.is_empty(), "no Princeton burst in {} bursts", bursts.len());
    // Cut out of the noise around it.
    assert!(read[0].pulses.len() <= princeton().len() + 8, "{} pulses", read[0].pulses.len());
}

/// A fast PSA remote's frame, which only the key search confirms, reaches the app over Bluetooth too.
#[test]
fn a_fast_psa_remote_streamed_over_bluetooth_reaches_the_key_search() {
    let mut seed = 0x9E37_79B9_7F4A_7C15u64;
    let words = squelched(common::PEUGEOT_208, &mut seed);
    let mut stream = BleStream::new(F433, true, 0);
    let bursts = receive(&mut stream, &replies(&words, 0, MAX_WORDS, &mut 0));
    let psa = bursts.iter().filter(|b| common::psa_waiting_for_its_key(&b.pulses)).count();
    assert!(psa >= 1, "no PSA frame in {} bursts", bursts.len());
}

/// Every remote KAT can create ("Add manually": KeeLoq makers, Nice, CAME, FAAC, Security+, …),
/// AM and FM: what the Remote streams of its press reads as the press itself reads.
#[test]
fn every_remote_reads_over_bluetooth_as_it_reads_directly() {
    let mut seed = 0x2545_F491_4F6C_DD1Du64;
    let (mut checked, mut failed) = (0, Vec::new());
    for (id, decode, frequency) in manual_remotes(0x1234) {
        let req = TxRequest {
            action: "next".into(),
            button: None,
            decode: Some(decode.clone()),
            pulses: Vec::new(),
            frequency,
            received: None,
            preset: None,
        };
        let Ok(p) = plan(&req) else { continue };
        let direct = kat_rx::identify_receive(&p.pulses, u64::from(frequency), p.fsk).unwrap();
        let Some(want) = direct.first().map(|r| r.name.clone()) else { continue };
        let words = squelched(&p.pulses, &mut seed);
        let mut stream = BleStream::new(frequency, p.fsk, 0);
        let bursts = receive(&mut stream, &replies(&words, 0, MAX_WORDS, &mut 0));
        let read = bursts.iter().any(|b| {
            kat_rx::identify_receive(&b.pulses, u64::from(frequency), p.fsk).unwrap().iter().any(|r| r.name == want)
        });
        checked += 1;
        if !read {
            failed.push(format!("{id} ({want}, {}): {} bursts", if p.fsk { "FM" } else { "AM" }, bursts.len()));
        }
    }
    assert!(checked >= 50, "only {checked} remotes checked");
    assert!(failed.is_empty(), "{} of {checked} not read over Bluetooth:\n{}", failed.len(), failed.join("\n"));
}

/// A reply lost on the way: the decoders restart at the gap, and the next press still reads.
#[test]
fn a_lost_reply_is_a_break_not_a_wrong_frame() {
    let mut seed = 0x9E37_79B9_7F4A_7C15u64;
    let mut words = squelched(&princeton(), &mut seed);
    words.extend(squelched(&princeton(), &mut seed));
    let mut all = replies(&words, 0, 40, &mut 1_000);
    all.remove(3);
    let mut stream = BleStream::new(F433, false, 0);
    let mut gaps = 0;
    let mut bursts = Vec::new();
    for r in &all {
        let out = stream.push_reply(r).unwrap();
        gaps += usize::from(out.gap);
        bursts.extend(out.bursts);
    }
    bursts.extend(stream.flush());
    assert_eq!(gaps, 1);
    assert!(bursts.iter().any(|b| names(&b.pulses, false).contains(&"Princeton".to_string())));
}

#[test]
fn what_is_not_a_pulse_reply_is_refused() {
    let mut stream = BleStream::new(F433, true, 1);
    let good = replies(&[0x8000 | 500, 500], 1, MAX_WORDS, &mut 0).remove(0);
    assert!(stream.push_reply(&good).is_ok());
    let mut short = good.clone();
    short.pop();
    assert!(stream.push_reply(&short).is_err(), "truncated");
    let mut other = good.clone();
    other[10] = 0;
    assert!(stream.push_reply(&other).is_err(), "the other receiver's");
    let mut declined = good.clone();
    declined[4] = 2;
    assert!(stream.push_reply(&declined).is_err(), "declined");
    let mut legacy = vec![0u8; 110];
    legacy[..4].copy_from_slice(b"KP1J");
    assert!(stream.push_reply(&legacy).is_err(), "a Dual RX report");
    assert!(stream.push_reply(&good[..HEADER - 1]).is_err());
}

// ---- transmit ---------------------------------------------------------------------------------

/// What the Remote does with the packets (`kat_tx_chunk`, `kat_tx_next`, the `Z` header): the
/// pulses it plays, the frequency, the preset code and the register image.
fn played(t: &BleTransmission) -> (Vec<i32>, u32, u8, Vec<u8>) {
    let mut words: Vec<u16> = Vec::new();
    let mut total = 0usize;
    for (i, y) in t.uploads.iter().enumerate() {
        assert_eq!(y.len(), PACKET);
        let offset = usize::from(u16::from_le_bytes([y[0], y[1]]));
        total = usize::from(u16::from_le_bytes([y[2], y[3]]));
        let n = usize::from(y[4]);
        assert!(n >= 1 && n <= TX_CHUNK_WORDS && offset == words.len() && offset == i * TX_CHUNK_WORDS && offset + n <= total);
        words.extend(y[6..6 + 2 * n].chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])));
    }
    assert_eq!(words.len(), total, "every word uploaded");
    let z = &t.play;
    assert_eq!(z.len(), PACKET);
    assert_eq!(usize::from(u16::from_le_bytes([z[4], z[5]])), total);
    let pulses = words.iter().filter_map(|&w| pulse_of(w)).map(|(level, us)| if level { us as i32 } else { -(us as i32) }).collect();
    let image = z[8..8 + usize::from(z[7])].to_vec();
    (pulses, u32::from_le_bytes([z[0], z[1], z[2], z[3]]), z[6], image)
}

/// `pulses` with adjacent pulses of one level merged, as a USB Flipper's `.sub` holds them.
fn merged(pulses: &[i32]) -> Vec<i64> {
    let mut m: Vec<i64> = Vec::new();
    for &p in pulses.iter().filter(|&&p| p != 0) {
        let p = i64::from(p);
        match m.last_mut() {
            Some(last) if (*last > 0) == (p > 0) => *last += p,
            _ => m.push(p),
        }
    }
    m
}

/// `kat_tx_preset_ok`: pairs of configuration registers, `00 00`, the 8-byte PA table.
fn preset_ok(image: &[u8]) -> bool {
    if image.len() < 10 || image.len() > TX_PRESET_MAX {
        return false;
    }
    let mut i = 0;
    while i + 1 < image.len() && !(image[i] == 0 && image[i + 1] == 0) {
        if image[i] > 0x2E {
            return false;
        }
        i += 2;
    }
    i + 2 + 8 == image.len()
}

/// Every remote KAT can create, sent through the Remote: the Flipper plays the transmission KAT
/// built (long gaps within 16 µs), and it reads as the same remote.
#[test]
fn every_remote_goes_out_over_bluetooth_as_planned() {
    let mut checked = 0;
    for (id, decode, frequency) in manual_remotes(0x1234) {
        let req = TxRequest {
            action: "next".into(),
            button: None,
            decode: Some(decode.clone()),
            pulses: Vec::new(),
            frequency,
            received: None,
            preset: None,
        };
        let Ok(p) = plan(&req) else { continue };
        let t = ble_transmission(&p.pulses, frequency, p.fsk.then_some(p.deviation_hz)).unwrap_or_else(|e| panic!("{id}: {e}"));
        let (pulses, f, code, image) = played(&t);
        assert_eq!(f, frequency, "{id}");
        assert_eq!(code, 0, "{id}: OOK plays with AM650");
        assert!(image.is_empty(), "{id}");
        let want = merged(&p.pulses);
        assert_eq!(pulses.len(), want.len(), "{id}");
        for (got, want) in pulses.iter().zip(&want) {
            assert_eq!(*got > 0, *want > 0, "{id}: level");
            assert!((i64::from(*got) - want).abs() <= 16, "{id}: {want} µs played as {got}");
        }
        assert_eq!(t.air_us, want.iter().map(|x| x.unsigned_abs()).sum::<u64>(), "{id}");
        let direct = kat_rx::identify_receive(&p.pulses, u64::from(frequency), p.fsk).unwrap();
        if let Some(name) = direct.first().map(|r| r.name.clone()) {
            let sent = kat_rx::identify_receive(&pulses, u64::from(frequency), p.fsk).unwrap();
            assert!(sent.iter().any(|r| r.name == name), "{id}: sent as {sent:?}, not {name}");
        }
        checked += 1;
    }
    assert!(checked >= 80, "only {checked}");
}

/// 2-FSK goes out with the preset a USB Flipper's `.sub` names: FM238 and FM476 by name, any other
/// deviation as a register image the Remote accepts.
#[test]
fn fsk_plays_with_the_preset_of_its_deviation() {
    let pulses = [500, -500, 1000, -1000, 500, -5000];
    let preset = |deviation: f64| {
        let (_, _, code, image) = played(&ble_transmission(&pulses, 433_920_000, Some(deviation)).unwrap());
        (code, image)
    };
    // 26 MHz / 2^17 × (8 + mantissa) × 2^exponent: FM238 is DEVIATN 0x04, FM476 0x47.
    assert_eq!(preset(2_380.371_093_75), (1, Vec::new()));
    assert_eq!(preset(47_607.421_875), (2, Vec::new()));
    for deviation in [19_042.968_75, 30_000.0, 12_695.3] {
        let (code, image) = preset(deviation);
        assert_eq!(code, 3, "{deviation} Hz");
        assert!(preset_ok(&image), "{deviation} Hz: {image:02X?}");
    }
    let (_, _, code, image) = played(&ble_transmission(&pulses, 433_920_000, None).unwrap());
    assert_eq!((code, image.len()), (0, 0), "OOK plays with AM650");
}

#[test]
fn what_the_remote_cannot_hold_is_refused() {
    assert!(ble_transmission(&[], 433_920_000, None).is_err());
    assert!(ble_transmission(&[0, 0], 433_920_000, None).is_err());
    let long: Vec<i32> = (0..=TX_MAX_WORDS).map(|i| if i % 2 == 0 { 300 } else { -300 }).collect();
    let e = ble_transmission(&long, 433_920_000, None).unwrap_err();
    assert!(e.contains("USB"), "{e}");
    assert!(ble_transmission(&long[..TX_MAX_WORDS], 433_920_000, None).is_ok());
    assert!(ble_transmission(&[61_000_000, -1000], 433_920_000, None).is_err(), "more than 60 s on air");
    // Pulses of one level merge, as in a .sub: 3 pulses, one upload.
    let t = ble_transmission(&[300, 200, -500, -500, 400], 433_920_000, None).unwrap();
    assert_eq!((t.words, t.uploads.len()), (3, 1));
    assert_eq!(played(&t).0, vec![500, -1000, 400]);
}

/// A receive preset (`C`, Remote 0.14) for each receiver: the firmware's own AM650, FM238, FM476 and
/// AM270 by name, every other preset (F4 for Ford and Jaguar Land Rover keys, F3 for PSA, …) as a
/// register image the Remote accepts, with its name for the Flipper's screen.
#[test]
fn every_receive_preset_fits_the_remote() {
    for (names, fm) in [(RX_PRESETS_AM, false), (RX_PRESETS_FM, true)] {
        for name in names {
            assert_eq!(rx_preset_is_fm(name), Ok(fm), "{name}");
            for role in [0u8, 1] {
                let p = ble_rx_preset(role, name).unwrap_or_else(|e| panic!("{name}: {e}"));
                assert_eq!(p.len(), PACKET, "{name}");
                assert_eq!(p[0], role, "{name}");
                let code = p[1];
                match *name {
                    "AM650" => assert_eq!(code, 0),
                    "FM238" => assert_eq!(code, 1),
                    "FM476" => assert_eq!(code, 2),
                    "AM270" => assert_eq!(code, 4),
                    _ => {
                        assert_eq!(code, 3, "{name}");
                        let image = &p[RX_IMAGE..RX_IMAGE + usize::from(p[2])];
                        assert!(preset_ok(image) && RX_IMAGE + image.len() <= RX_NAME_AT, "{name}: {image:02X?}");
                        assert!(p[RX_IMAGE + image.len()..RX_NAME_AT].iter().all(|&b| b == 0), "{name}");
                    }
                }
                if code != 3 {
                    assert!(p[2..RX_NAME_AT].iter().all(|&b| b == 0), "{name}: no image");
                }
                let label: Vec<u8> = p[RX_NAME_AT..].iter().copied().take_while(|&b| b != 0).collect();
                assert_eq!(label, name.as_bytes(), "{name}");
            }
        }
    }
    // F4, Ford's and Jaguar Land Rover's: 2-FSK ±14.28 kHz (DEVIATN 0x31).
    let f4 = ble_rx_preset(1, "f4").unwrap();
    let image = &f4[RX_IMAGE..RX_IMAGE + usize::from(f4[2])];
    let deviatn = image.chunks_exact(2).take_while(|p| p != &[0, 0]).find(|p| p[0] == 0x15).map(|p| p[1]);
    assert_eq!(deviatn, Some(0x31));
    assert!(ble_rx_preset(2, "F4").is_err(), "two receivers");
    assert!(ble_rx_preset(0, "FM999").is_err());
}

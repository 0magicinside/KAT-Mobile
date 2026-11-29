use kat_rx::{identify_receive, mobile_tx, PulseStreamSession};

/// Deterministic CC1101 AGC noise pulses between real frames.
fn cc1101_noise(n: usize, seed: &mut u64, level: &mut bool) -> Vec<i32> {
    (0..n)
        .map(|_| {
            *seed ^= *seed << 13;
            *seed ^= *seed >> 7;
            *seed ^= *seed << 17;
            *level = !*level;
            let dur = 18 + (*seed % 230) as i32;
            if *level { dur } else { -dur }
        })
        .collect()
}

/// Build an encoded remote's pulse train using KAT's own encoder (`mobile_tx::plan`).
fn encode_remote(decode_json: &str, frequency: u64, received: &str) -> Vec<i32> {
    let req_json = format!(
        r#"{{"action":"next","frequency":{frequency},"received":"{received}","decode":{decode_json}}}"#
    );
    let req: mobile_tx::TxRequest = serde_json::from_str(&req_json).unwrap();
    let plan = mobile_tx::plan(&req).expect("plan failed");
    plan.pulses
}

#[test]
fn am_ook_princeton_is_extracted_from_cc1101_noise() {
    // 24-bit Princeton pulse train buried in 2000 noise pulses before and after.
    let mut signal = Vec::new();
    for _ in 0..4 {
        for bit in "101001011001011010010110".chars() {
            if bit == '1' {
                signal.push(1170);
                signal.push(-390);
            } else {
                signal.push(390);
                signal.push(-1170);
            }
        }
        signal.push(390);
        signal.push(-11700);
    }

    let mut seed = 0x2545_F491_4F6C_DD1Du64;
    let mut lvl = false;
    let mut stream = cc1101_noise(2000, &mut seed, &mut lvl);
    stream.extend_from_slice(&signal);
    stream.extend(cc1101_noise(2000, &mut seed, &mut lvl));

    let mut rx = PulseStreamSession::new(433_920_000, false);
    let mut bursts = Vec::new();
    for chunk in stream.chunks(64) {
        bursts.extend(rx.feed(chunk, false));
    }
    bursts.extend(rx.flush());

    assert!(
        bursts.iter().any(|b| b.modulation == "AM"
            && identify_receive(&b.pulses, 433_920_000, false)
                .unwrap()
                .iter()
                .any(|r| r.name == "Princeton")),
        "Princeton not extracted from AM noise stream (bursts: {})",
        bursts.len()
    );
}

#[test]
fn fm_2fsk_kia_v3_v4_is_extracted_in_both_normal_and_inverted_polarity() {
    // Real KAT-encoded FM / 2-FSK (FM476) rolling-code car keyfob frame (433.92 MHz FM).
    let kia_decode = r#"{"protocol":"Kia V3/V4","serial":1193046,"button":1,"counter":5,"crc_valid":true,"data":"0","bits":68,"encoder_capable":true}"#;
    let signal = encode_remote(kia_decode, 433_920_000, "FM");
    assert!(signal.len() > 80);

    for invert in [false, true] {
        let mut seed = if invert { 0xCAFE_BABE_1234_5678 } else { 0x1122_3344_5566_7788 };
        let mut lvl = false;
        let mut stream = cc1101_noise(1500, &mut seed, &mut lvl);
        if invert {
            stream.extend(signal.iter().map(|&d| -d));
        } else {
            stream.extend_from_slice(&signal);
        }
        stream.extend(cc1101_noise(1500, &mut seed, &mut lvl));

        let mut rx = PulseStreamSession::new(433_920_000, true);
        let mut bursts = Vec::new();
        for chunk in stream.chunks(48) {
            bursts.extend(rx.feed(chunk, false));
        }
        bursts.extend(rx.flush());

        assert!(
            bursts.iter().any(|b| b.modulation == "FM"
                && identify_receive(&b.pulses, 433_920_000, true)
                    .unwrap()
                    .iter()
                    .any(|r| r.name == "Kia V3/V4")),
            "Kia V3/V4 (invert={invert}) not extracted from FM 2-FSK noise stream (bursts: {})",
            bursts.len()
        );
    }
}

#[test]
fn encrypted_rolling_code_keeloq_doorhan_is_extracted_with_embedded_keys() {
    let doorhan = r#"{"protocol":"KeeLoq (DoorHan)","serial":4660,"button":2,"counter":3,"crc_valid":true,"data":"B910EF112C480004","bits":64,"encoder_capable":true}"#;
    let signal = encode_remote(doorhan, 433_920_000, "AM");

    let mut seed = 0x9E37_79B9_7F4A_7C15u64;
    let mut lvl = false;
    let mut stream = cc1101_noise(1000, &mut seed, &mut lvl);
    stream.extend_from_slice(&signal);
    stream.extend(cc1101_noise(1000, &mut seed, &mut lvl));

    let mut rx = PulseStreamSession::new(433_920_000, false);
    let mut bursts = Vec::new();
    for chunk in stream.chunks(64) {
        bursts.extend(rx.feed(chunk, false));
    }
    bursts.extend(rx.flush());

    assert!(
        bursts.iter().any(|b| b.modulation == "AM"
            && identify_receive(&b.pulses, 433_920_000, false)
                .unwrap()
                .iter()
                .any(|r| r.name == "KeeLoq")),
        "KeeLoq DoorHan not extracted from AM stream (bursts: {})",
        bursts.len()
    );
}

#[test]
fn overrun_break_flushes_cleanly_and_pure_noise_produces_no_false_captures() {
    let mut seed = 0xDEAD_BEEF_CAFE_0001u64;
    let mut lvl = false;
    let noise_a = cc1101_noise(4000, &mut seed, &mut lvl);
    let noise_b = cc1101_noise(4000, &mut seed, &mut lvl);

    let mut rx = PulseStreamSession::new(433_920_000, false);
    let mut bursts = Vec::new();
    bursts.extend(rx.feed(&noise_a, false));
    // Simulate `.` overrun marker between chunks
    bursts.extend(rx.feed(&noise_b, true));
    bursts.extend(rx.flush());

    let false_positives: Vec<_> = bursts
        .iter()
        .filter(|b| !identify_receive(&b.pulses, 433_920_000, false).unwrap().is_empty())
        .collect();
    assert!(
        false_positives.is_empty(),
        "Pure CC1101 noise should not decode as valid protocols: {}",
        false_positives.len()
    );
}

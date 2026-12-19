//! Recordings more than one test file reads.
#![allow(dead_code)] // each test file uses what it needs

/// One frame of a 2016 Peugeot 208 remote (BF2 TEA, 2-FSK, a ~110 µs half bit): 192 pulses of
/// KAT-Recordings' `psa/more/2016_peugeot_208_k2.sub`, which desktop KAT reads as serial AE74FA.
/// No decoder confirms it on its own: only PSA's key search does.
pub const PEUGEOT_208: &[i32] = &[
    114, -112, 112, -106, 114, -108, 112, -110, 110, -106, 116, -108, 112, -110, 110, -106, 116,
    -108, 112, -104, 118, -106, 110, -112, 112, -110, 108, -108, 112, -112, 114, -102, 114, -108,
    112, -112, 108, -114, 108, -112, 114, -104, 116, -102, 116, -218, 220, -222, 224, -216, 224,
    -216, 222, -112, 112, -110, 106, -226, 106, -112, 108, -112, 220, -114, 110, -216, 226, -216,
    114, -108, 224, -218, 110, -112, 112, -108, 112, -110, 218, -224, 108, -112, 216, -114, 110,
    -216, 116, -106, 116, -104, 112, -114, 220, -218, 114, -108, 222, -216, 222, -226, 214, -222,
    114, -108, 224, -106, 114, -220, 112, -106, 220, -112, 112, -106, 114, -222, 222, -216, 224,
    -106, 114, -106, 112, -110, 114, -108, 110, -112, 112, -218, 110, -112, 218, -112, 110, -218,
    222, -110, 110, -226, 220, -108, 112, -106, 110, -112, 114, -106, 110, -224, 110, -110, 218,
    -110, 112, -224, 110, -106, 220, -114, 106, -226, 218, -110, 444, -440, 110, -108, 112, -112,
    110, -106, 114, -106, 118, -106, 112, -108, 110, -112, 110, -112, 108, -110, 112, -110, 108,
    -114, 108, -112, 110, -110
];

/// Whether `pulses` hold a PSA frame waiting for the key search, as KAT Mobile decodes a burst.
pub fn psa_waiting_for_its_key(pulses: &[i32]) -> bool {
    kat_rx::mobile_tx::decode(pulses, 433_920_000, true, true)
        .unwrap()
        .iter()
        .any(|d| d.name == "PSA" && d.integrity == "Key search pending")
}

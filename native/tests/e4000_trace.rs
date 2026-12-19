// SPDX-License-Identifier: GPL-2.0-or-later
//! The E4000 tuner driver (native/src/rtlsdr/tuners/e4k.rs) against librtlsdr's own. The scenario
//! in testdata/e4000.scn was run through the C driver (tuner_e4k.c and the E4000 glue in
//! librtlsdr.c) by desktop KAT's vendor/rtl-sdr-rs/tools/tuner_trace.c, against the same model of
//! the tuner's registers as [Bus] here, and its output kept as testdata/e4000.trace (both copied
//! from desktop KAT, whose port passes the same check). The Rust driver must make the same I2C
//! transactions, byte for byte, and fail where the C fails: init, every band edge, the keyfob
//! bands, an unlocked PLL, the IF filters, every gain, standby and a crystal the PLL refuses.

use std::fmt::Write;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use kat_rx::rtlsdr::device::{BLOCK_IIC, CTRL_IN, CTRL_OUT};
use kat_rx::rtlsdr::tuners::e4k::E4k;
use kat_rx::rtlsdr::tuners::Tuner;
use kat_rx::rtlsdr::{Device, Result, UsbTransport};

/// The devices on the RTL2832U's I2C bus: 256 registers per address, the register pointer the
/// last write set, and read overrides (`(stored & and) | or`) for status registers. Transactions
/// are written as tuner_trace.c writes them: `W <addr>: <bytes>`, `R <addr>: <bytes>`.
#[derive(Debug)]
struct Bus {
    regs: Vec<[u8; 256]>,
    ptr: [u8; 256],
    ovrs: Vec<(u8, u8, u8, u8)>,
    trace: String,
}

impl Bus {
    fn new() -> Self {
        Bus { regs: vec![[0; 256]; 256], ptr: [0; 256], ovrs: Vec::new(), trace: String::new() }
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!(" {b:02x}")).collect()
}

/// The RTL2832U's USB control transfers, as far as a tuner driver uses them: I2C only.
#[derive(Debug)]
struct I2cOverUsb(Arc<Mutex<Bus>>);

impl UsbTransport for I2cOverUsb {
    fn read_control(
        &self,
        request_type: u8,
        _request: u8,
        value: u16,
        index: u16,
        buf: &mut [u8],
        _timeout: Duration,
    ) -> Result<usize> {
        assert_eq!(request_type, CTRL_IN);
        assert_eq!(index >> 8, BLOCK_IIC, "a tuner driver only reads over I2C");
        let addr = value as u8;
        let mut bus = self.0.lock().unwrap();
        let start = bus.ptr[usize::from(addr)];
        for (i, b) in buf.iter_mut().enumerate() {
            let reg = start.wrapping_add(i as u8);
            let mut v = bus.regs[usize::from(addr)][usize::from(reg)];
            for &(a, r, and, or) in &bus.ovrs {
                if (a, r) == (addr, reg) {
                    v = (v & and) | or;
                }
            }
            *b = v;
        }
        let line = format!("R {addr:02x}:{}\n", hex(buf));
        bus.trace.push_str(&line);
        Ok(buf.len())
    }

    fn write_control(
        &self,
        request_type: u8,
        _request: u8,
        value: u16,
        index: u16,
        buf: &[u8],
        _timeout: Duration,
    ) -> Result<usize> {
        assert_eq!(request_type, CTRL_OUT);
        assert_eq!(index >> 8, BLOCK_IIC, "a tuner driver only writes over I2C");
        let addr = value as u8;
        let mut bus = self.0.lock().unwrap();
        if let Some((&first, rest)) = buf.split_first() {
            bus.ptr[usize::from(addr)] = first;
            for (i, &val) in rest.iter().enumerate() {
                bus.regs[usize::from(addr)][usize::from(first.wrapping_add(i as u8))] = val;
            }
        }
        let line = format!("W {addr:02x}:{}\n", hex(buf));
        bus.trace.push_str(&line);
        Ok(buf.len())
    }
}

/// Runs a scenario (the language of tuner_trace.c) and returns its trace. `gainmode` and `gain`
/// are librtlsdr's separate calls (`e4000_set_gain_mode`, `e4000_set_gain`), which the app's
/// manual gain makes one after the other.
fn run(scenario: &str) -> String {
    let bus = Arc::new(Mutex::new(Bus::new()));
    let dev = Device::new(Box::new(I2cOverUsb(Arc::clone(&bus))));
    let mut out = String::new();
    let mut tuner: Option<E4k> = None;
    for raw in scenario.lines() {
        let line = raw.split('#').next().unwrap_or("").trim_end_matches(' ');
        let words: Vec<&str> = line.split_whitespace().collect();
        let Some((&op, args)) = words.split_first() else { continue };
        writeln!(out, "> {line}").unwrap();
        let hex = |i: usize| u8::from_str_radix(args[i], 16).unwrap();
        let num = || args.first().map_or(0, |a| a.parse::<i64>().unwrap());
        match op {
            "tuner" => {
                assert_eq!(args[0], "e4000");
                *bus.lock().unwrap() = Bus::new();
                tuner = Some(E4k::new());
            }
            "xtal" => tuner.as_mut().unwrap().set_xtal_freq(num() as u32).unwrap(),
            "reg" => bus.lock().unwrap().regs[usize::from(hex(0))][usize::from(hex(1))] = hex(2),
            "ovr" => {
                let (addr, reg) = (hex(0), hex(1));
                let mut b = bus.lock().unwrap();
                b.ovrs.retain(|o| (o.0, o.1) != (addr, reg));
                b.ovrs.push((addr, reg, hex(2), hex(3)));
            }
            _ => {
                let t = tuner.as_mut().expect("a tuner line first");
                let r = match op {
                    "init" => t.init(&dev),
                    "exit" => t.exit(&dev),
                    "freq" => t.set_freq(&dev, num() as u32),
                    "bw" => t.set_bandwidth(&dev, num() as u32, 0),
                    "gain" => t.set_gain_tenths(&dev, num() as i32),
                    "gainmode" => t.set_gain_mode(&dev, num() != 0),
                    _ => panic!("unknown operation {op}"),
                };
                out.push_str(&std::mem::take(&mut bus.lock().unwrap().trace));
                writeln!(out, "= {}", if r.is_ok() { "ok" } else { "err" }).unwrap();
            }
        }
    }
    out
}

#[test]
fn e4000_makes_librtlsdrs_transactions() {
    let ours = run(include_str!("testdata/e4000.scn"));
    let librtlsdr = include_str!("testdata/e4000.trace");
    let (mut ours_lines, mut c_lines) = (ours.lines(), librtlsdr.lines());
    let mut context = String::new();
    for n in 1.. {
        match (ours_lines.next(), c_lines.next()) {
            (None, None) => break,
            (o, c) => {
                if let Some(l) = o.filter(|l| l.starts_with('>')) {
                    context = l.to_string();
                }
                assert_eq!(o, c, "line {n} (after `{context}`)");
            }
        }
    }
}

/// The app's manual gain is librtlsdr's gain mode then gain; auto is the gain mode alone.
#[test]
fn app_gain_is_librtlsdrs_gain_mode_then_gain() {
    use kat_rx::rtlsdr::TunerGain;
    let trace = |f: &dyn Fn(&mut E4k, &Device) -> Result<()>| {
        let bus = Arc::new(Mutex::new(Bus::new()));
        let dev = Device::new(Box::new(I2cOverUsb(Arc::clone(&bus))));
        let mut t = E4k::new();
        f(&mut t, &dev).unwrap();
        let s = std::mem::take(&mut bus.lock().unwrap().trace);
        s
    };
    assert_eq!(
        trace(&|t, d| t.set_gain(d, TunerGain::Manual(290))),
        trace(&|t, d| {
            t.set_gain_mode(d, true)?;
            t.set_gain_tenths(d, 290)
        })
    );
    assert_eq!(
        trace(&|t, d| t.set_gain(d, TunerGain::Auto)),
        trace(&|t, d| t.set_gain_mode(d, false))
    );
}

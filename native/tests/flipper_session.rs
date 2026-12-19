//! KAT Mobile's Flipper Zero session (`mobile_flipper.rs`) against a simulated Flipper command line,
//! as desktop KAT's tests simulate it (`src/radio/flipper.rs`): the prompt after Ctrl+C and after
//! every command, `rx_raw` streaming its text until Ctrl+C, `storage` and `tx_from_file`, and the
//! firmware's refusals.

use std::collections::{HashMap, VecDeque};
use std::io::{self, Read, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use kat_rx::mobile_flipper::{FlipperBurst, FlipperSession};

mod common;

#[derive(Default)]
struct Log {
    commands: Vec<String>,
    files: HashMap<String, Vec<u8>>,
    transmitted: Vec<String>,
    /// The radio (`0` / `1`) each `tx_from_file` asked for.
    tx_devices: Vec<String>,
    /// A command asked for radio 1 with no external driver on the SD card (Momentum and the
    /// official firmware restart there).
    crashed: bool,
}

struct FakeFlipper {
    out: VecDeque<u8>,
    line: Vec<u8>,
    /// `rx_raw`'s text still to come (Some while it runs).
    streaming: Option<VecDeque<u8>>,
    rx_script: Vec<u8>,
    /// `storage write_chunk`: the file and the bytes still to take as its data.
    chunk: Option<(String, usize)>,
    /// What every `subghz` command answers instead of running (an app open, …).
    subghz_refusal: Option<&'static str>,
    refuse_tx: bool,
    /// Never answers at all (not a Flipper's console).
    mute: bool,
    /// The external CC1101's driver on the SD card, and a module on the GPIO header.
    driver: bool,
    module: bool,
    /// doctor-firmware's console: `rx_raw <Hz> [device] [preset]`.
    doctor: bool,
    unplugged: Arc<AtomicBool>,
    log: Arc<Mutex<Log>>,
}

impl FakeFlipper {
    fn new(rx_script: Vec<u8>) -> (Self, Arc<Mutex<Log>>, Arc<AtomicBool>) {
        let log = Arc::new(Mutex::new(Log::default()));
        let unplugged = Arc::new(AtomicBool::new(false));
        let fake = Self {
            out: VecDeque::new(),
            line: Vec::new(),
            streaming: None,
            rx_script,
            chunk: None,
            subghz_refusal: None,
            refuse_tx: false,
            mute: false,
            driver: false,
            module: false,
            doctor: false,
            unplugged: Arc::clone(&unplugged),
            log: Arc::clone(&log),
        };
        (fake, log, unplugged)
    }

    fn say(&mut self, text: &str) {
        self.out.extend(text.as_bytes());
    }

    fn prompt(&mut self) {
        self.say("\r\n>: ");
    }

    fn byte(&mut self, b: u8) {
        if self.mute {
            return;
        }
        if let Some((path, left)) = self.chunk.as_mut() {
            self.log.lock().unwrap().files.entry(path.clone()).or_default().push(b);
            *left -= 1;
            if *left == 0 {
                self.chunk = None;
                self.prompt();
            }
            return;
        }
        if self.streaming.is_some() {
            if b == 0x03 {
                self.streaming = None;
                self.prompt();
            }
            return;
        }
        match b {
            0x03 => {
                self.line.clear();
                self.prompt();
            }
            b'\r' => {
                let cmd = String::from_utf8_lossy(&self.line).trim().to_string();
                self.line.clear();
                self.handle(&cmd);
            }
            b'\n' => {}
            _ => self.line.push(b),
        }
    }

    fn handle(&mut self, cmd: &str) {
        if !cmd.is_empty() {
            self.log.lock().unwrap().commands.push(cmd.to_string());
        }
        let words: Vec<&str> = cmd.split_whitespace().collect();
        if let (Some(text), ["subghz", ..]) = (self.subghz_refusal, words.as_slice()) {
            self.say(&format!("\x1b[31m{text}\x1b[0m"));
            self.prompt();
            return;
        }
        match words.as_slice() {
            [] => {}
            ["info", "device"] => self.say(
                "hardware.name                 : Kitty\r\nhardware.uid                  : 0123456789ABCDEF\r\n\
                 firmware.commit.hash          : 1a2b3c4\r\nfirmware.branch.name          : dev\r\n\
                 firmware.version              : mntm-009\r\nfirmware.origin.fork          : Momentum\r\n",
            ),
            ["subghz"] => self.say(
                "Usage:\r\nsubghz <cmd> <args>\r\nCmd list:\r\n\
                 \trx <frequency:in Hz> <device: 0 - CC1101_INT, 1 - CC1101_EXT>\t - Receive\r\n\
                 \trx_raw <frequency:in Hz>\t - Receive RAW\r\n\
                 \ttx_from_file <file_name: path_file> <repeat: count> <device: 0 - CC1101_INT, 1 - CC1101_EXT>\t - Transmitting from file\r\n",
            ),
            ["storage", "list", "/ext/apps_data/subghz/plugins"] => {
                if self.driver {
                    self.say("\t[F] radio_device_cc1101_ext.fal 9940b\r\n");
                } else {
                    self.say("Storage error: file/dir not exist\r\n");
                }
            }
            ["subghz", "rx", f, device] => {
                if *device == "1" && !self.driver {
                    self.log.lock().unwrap().crashed = true;
                    self.unplugged.store(true, Ordering::SeqCst);
                    return;
                }
                let on = u8::from(*device == "1" && self.module);
                self.say(&format!("Listening at frequency: {f} device: {on}. Press CTRL+C to stop\r\n"));
                self.streaming = Some(VecDeque::new());
                return; // the prompt comes after Ctrl+C
            }
            // Not a frequency: the usage line (doctor-firmware's names the presets its rx_raw takes).
            ["subghz", "rx_raw", f, ..] if f.parse::<u32>().is_err() => {
                if self.doctor {
                    let usage = doctor_usage(&words[2..]);
                    self.say(&usage);
                } else {
                    self.say("Usage: subghz rx_raw <Frequency: in Hz>\r\n");
                }
            }
            ["subghz", "rx_raw", f] => {
                self.say(&format!("Listening at {f}. Press CTRL+C to stop\r\n"));
                self.streaming = Some(self.rx_script.iter().copied().collect());
                return; // the prompt comes after Ctrl+C
            }
            ["subghz", "rx_raw", f, _device, preset] if self.doctor => {
                if !["AM270", "AM650", "AM101", "FM238", "FM12K", "FM20K", "FM20KR", "FM14K", "FM476", "F4"].contains(preset) {
                    let usage = doctor_usage(&words[2..]);
                    self.say(&usage);
                } else {
                    self.say(&format!("Listening at {f} on cc1101_int, preset {preset}. Press CTRL+C to stop\r\n"));
                    self.streaming = Some(self.rx_script.iter().copied().collect());
                    return; // the prompt comes after Ctrl+C
                }
            }
            ["storage", "mkdir", _] => self.say("Storage error: File/Dir already exists\r\n"),
            ["storage", "remove", path] => {
                self.log.lock().unwrap().files.remove(*path);
            }
            ["storage", "write_chunk", path, n] => {
                self.say("Ready\r\n");
                self.chunk = Some((path.to_string(), n.parse().unwrap()));
                return; // the prompt comes after the data
            }
            ["subghz", "tx_from_file", path, "1", device @ ("0" | "1")] => {
                if *device == "1" && !self.driver {
                    self.log.lock().unwrap().crashed = true;
                    self.unplugged.store(true, Ordering::SeqCst);
                    return;
                }
                self.log.lock().unwrap().tx_devices.push(device.to_string());
                if self.refuse_tx {
                    self.say("Transmission on this frequency is restricted in your settings/region\r\n");
                } else {
                    let mut log = self.log.lock().unwrap();
                    let file = String::from_utf8_lossy(log.files.get(*path).map_or(&[][..], |f| f)).to_string();
                    log.transmitted.push(file);
                    drop(log);
                    self.say(&format!(
                        "Listening at \x1b[0;33m{path}\x1b[0m. Frequency=433920000, Protocol=RAW\r\n\r\nPress CTRL+C to stop\r\n\r\n.."
                    ));
                }
            }
            _ => self.say(&format!("`{cmd}` command not found\r\n")),
        }
        self.prompt();
    }
}

/// doctor-firmware's refusal of `rx_raw`'s arguments (`cli_print_usage`, lib/toolbox/cli/
/// cli_command.c): a preset it lacks (F3 without its SD card's setting_user), or no frequency.
fn doctor_usage(args: &[&str]) -> String {
    format!(
        "subghz rx_raw: illegal option -- {}\r\nusage: subghz rx_raw <Frequency: in Hz> [Device: 0 - internal, 1 - external] \
         [Preset: AM270|AM650|AM101|FM238|FM12K|FM20K|FM20KR|FM14K|FM476|F4|<setting_user name>]",
        args.join(" ")
    )
}

impl Read for FakeFlipper {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.unplugged.load(Ordering::SeqCst) {
            return Ok(0);
        }
        // While rx_raw runs, a little more of its text each read, as the pulses arrive.
        if let Some(s) = self.streaming.as_mut() {
            for _ in 0..700 {
                match s.pop_front() {
                    Some(b) => self.out.push_back(b),
                    None => break,
                }
            }
        }
        if self.out.is_empty() {
            std::thread::sleep(Duration::from_millis(1));
            return Err(io::ErrorKind::TimedOut.into());
        }
        let n = buf.len().min(self.out.len());
        for b in &mut buf[..n] {
            *b = self.out.pop_front().unwrap();
        }
        Ok(n)
    }
}

impl Write for FakeFlipper {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        if self.unplugged.load(Ordering::SeqCst) {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        for &b in data {
            self.byte(b);
        }
        Ok(data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

/// A Princeton press (24 bits, 390/1170 µs, sent four times), as iq_pipeline.rs builds it.
fn princeton() -> Vec<i32> {
    let mut p = Vec::new();
    for _ in 0..4 {
        for c in "101001011001011010010110".chars() {
            let (high, low) = if c == '1' { (1170, 390) } else { (390, 1170) };
            p.push(high);
            p.push(-low);
        }
        p.push(390);
        p.push(-11_700);
    }
    p
}

/// Noise as a Flipper's CC1101 gives it between transmissions: short, irregular pulses.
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

/// `rx_raw`'s text for `pulses`: `+n`/`-n` words, a line break every 256 (as the firmware).
fn rx_raw_text(pulses: &[i32]) -> Vec<u8> {
    let mut t = String::new();
    for (i, p) in pulses.iter().enumerate() {
        t.push_str(&if *p > 0 { format!("+{p} ") } else { format!("{p} ") });
        if i % 256 == 255 {
            t.push_str("\r\n\n");
        }
    }
    t.into_bytes()
}

/// Noise, a Princeton press, noise.
fn stream_with_a_press() -> (Vec<i32>, usize) {
    let (mut seed, mut level) = (0x5851_F42D_4C95_7F2Du64, false);
    let mut pulses = noise(3000, &mut seed, &mut level);
    let press = princeton();
    if level {
        pulses.push(-180); // the noise ends LOW before the press starts HIGH
    }
    pulses.extend_from_slice(&press);
    level = false;
    pulses.extend(noise(3000, &mut seed, &mut level));
    (pulses, press.len())
}

fn is_princeton(b: &FlipperBurst) -> bool {
    kat_rx::identify_receive(&b.pulses, 433_920_000, false).unwrap().iter().any(|r| r.name == "Princeton")
}

/// Receive until the stream has been read and a while longer, then stop.
fn receive_all(s: &mut FlipperSession) -> Vec<FlipperBurst> {
    let mut bursts = Vec::new();
    for _ in 0..400 {
        let out = s.pump();
        assert!(out.error.is_none() && !out.closed, "{:?}", out.error);
        bursts.extend(out.bursts);
    }
    let out = s.stop_rx();
    assert!(out.error.is_none(), "{:?}", out.error);
    bursts.extend(out.bursts);
    bursts
}

/// A fast PSA remote's frame (no decoder confirms it, only the key search) is cut out of the stream
/// and reaches the app, which runs the search: received with an FM preset on doctor-firmware.
#[test]
fn a_fast_psa_remote_reaches_the_app_for_its_key_search() {
    let (mut seed, mut level) = (0x9E37_79B9_7F4A_7C15u64, false);
    let mut pulses = noise(2000, &mut seed, &mut level);
    for _ in 0..2 {
        if level {
            pulses.push(-180); // the noise ends LOW before the frame starts HIGH
        }
        pulses.extend_from_slice(common::PEUGEOT_208);
        pulses.push(-20_000);
        level = false;
        pulses.extend(noise(2000, &mut seed, &mut level));
    }
    let (mut fake, _, _) = FakeFlipper::new(rx_raw_text(&pulses));
    fake.doctor = true;
    let mut s = FlipperSession::open(fake).expect("a session past the banner");
    let start = s.start_rx(433_920_000, Some("FM476")).unwrap();
    assert!(start.fm);
    let bursts = receive_all(&mut s);
    let psa = bursts.iter().filter(|b| common::psa_waiting_for_its_key(&b.pulses)).count();
    assert!(psa >= 1, "no PSA frame in {} bursts", bursts.len());
}

#[test]
fn a_press_in_the_stream_reaches_the_app_cut_out_of_the_noise() {
    let (pulses, press_len) = stream_with_a_press();
    let (fake, log, _) = FakeFlipper::new(rx_raw_text(&pulses));
    let mut s = FlipperSession::open(fake).expect("a session past the banner");
    s.start_rx(433_920_000, None).unwrap();
    assert_eq!(s.receiving(), Some(433_920_000));
    let bursts = receive_all(&mut s);
    let princeton: Vec<&FlipperBurst> = bursts.iter().filter(|b| is_princeton(b)).collect();
    assert!(!princeton.is_empty(), "no Princeton burst in {} bursts", bursts.len());
    // Cut out of the noise: about the press, not the 6000 noise pulses around it.
    assert!(princeton[0].pulses.len() <= press_len + 8, "{} pulses", princeton[0].pulses.len());
    assert!(princeton[0].end_us > princeton[0].start_us);
    // Noise alone gives no burst: every burst decodes.
    assert!(bursts.iter().all(|b| !kat_rx::identify_receive(&b.pulses, 433_920_000, false).unwrap().is_empty()));
    assert_eq!(s.receiving(), None);
    assert_eq!(log.lock().unwrap().commands, vec!["subghz rx_raw 433920000"]);
}

#[test]
fn a_transmission_goes_through_the_sd_card_and_receiving_resumes() {
    let (fake, log, _) = FakeFlipper::new(Vec::new());
    let mut s = FlipperSession::open(fake).unwrap();
    s.start_rx(433_920_000, None).unwrap();
    let press = princeton();
    s.transmit(&press, 433_591_000, None).expect("sent");
    assert_eq!(s.receiving(), Some(433_920_000), "receiving starts again");
    {
        let log = log.lock().unwrap();
        assert_eq!(log.transmitted.len(), 1);
        let file = &log.transmitted[0];
        assert!(
            file.starts_with(
                "Filetype: Flipper SubGhz RAW File\nVersion: 1\nFrequency: 433591000\nPreset: FuriHalSubGhzPresetOok650Async\nProtocol: RAW\nRAW_Data: 1170 -390 390 -1170"
            ),
            "{file}"
        );
        let values: Vec<i64> =
            file.lines().filter_map(|l| l.strip_prefix("RAW_Data:")).flat_map(|l| l.split_whitespace().map(|v| v.parse::<i64>().unwrap())).collect();
        assert_eq!(values.iter().map(|v| v.unsigned_abs()).sum::<u64>(), press.iter().map(|v| u64::from(v.unsigned_abs())).sum::<u64>());
        let c = &log.commands;
        let at = |prefix: &str| c.iter().position(|x| x.starts_with(prefix)).unwrap_or_else(|| panic!("no {prefix} in {c:?}"));
        assert!(at("subghz rx_raw") < at("storage mkdir"));
        assert!(at("storage remove /ext/apps_data/kat/tx.sub") < at("storage write_chunk /ext/apps_data/kat/tx.sub"));
        assert_eq!(c.iter().filter(|x| x.starts_with("subghz rx_raw")).count(), 2, "{c:?}");
        assert!(c.last().unwrap().starts_with("subghz rx_raw"), "{c:?}");
        assert!(at("subghz tx_from_file /ext/apps_data/kat/tx.sub 1 0") < c.len() - 1);
    }
    // 2-FSK: the file names the preset of its deviation (FM476's, which every firmware has).
    s.transmit(&press, 433_920_000, Some(47_607.421875)).unwrap();
    assert!(log.lock().unwrap().transmitted[1].contains("\nPreset: FuriHalSubGhzPreset2FSKDev476Async\n"));
}

#[test]
fn refusals_come_back_in_words() {
    let (mut fake, _, _) = FakeFlipper::new(Vec::new());
    fake.subghz_refusal = Some("subghz command cannot be run while an application is open");
    let mut s = FlipperSession::open(fake).unwrap();
    let e = s.start_rx(433_920_000, None).unwrap_err().to_string();
    assert!(e.contains("an app is open on the Flipper"), "{e}");
    assert_eq!(s.receiving(), None);

    let (mut fake, log, _) = FakeFlipper::new(Vec::new());
    fake.refuse_tx = true;
    let mut s = FlipperSession::open(fake).unwrap();
    let e = s.transmit(&princeton(), 433_920_000, None).unwrap_err().to_string();
    assert!(e.contains("restricted"), "{e}");
    assert!(log.lock().unwrap().transmitted.is_empty());
    assert!(s.transmit(&[], 433_920_000, None).is_err(), "nothing to send");
}

#[test]
fn a_port_that_never_answers_is_no_flipper() {
    let (mut fake, _, _) = FakeFlipper::new(Vec::new());
    fake.mute = true;
    let e = FlipperSession::open(fake).err().expect("refused").to_string();
    assert!(e.contains("no answer from its console"), "{e}");
}

#[test]
fn unplugging_ends_the_session() {
    let (pulses, _) = stream_with_a_press();
    let (fake, _, unplugged) = FakeFlipper::new(rx_raw_text(&pulses));
    let mut s = FlipperSession::open(fake).unwrap();
    s.start_rx(433_920_000, None).unwrap();
    assert!(!s.pump().closed);
    unplugged.store(true, Ordering::SeqCst);
    let out = s.pump();
    assert!(out.closed && out.error.is_some(), "{:?}", out.error);
    assert!(s.is_closed() && s.receiving().is_none());
    assert!(s.start_rx(433_920_000, None).is_err());
    assert!(s.transmit(&princeton(), 433_920_000, None).is_err());
}

/// The external CC1101 asked for (Momentum's console: its `rx_raw` takes no radio): sending moves
/// to the module, receiving stays on the built-in radio and starts again at once, and the probe
/// sends nothing.
#[test]
fn the_external_radio_sends_and_receiving_stays_built_in() {
    let (mut fake, log, _) = FakeFlipper::new(Vec::new());
    fake.driver = true;
    fake.module = true;
    let mut s = FlipperSession::open(fake).unwrap();
    s.start_rx(433_920_000, None).unwrap();
    let report = s.use_radio(true).expect("probed");
    assert_eq!((report.rx, report.tx), (0, 1));
    assert!(report.summary.starts_with("external CC1101 for sending"), "{}", report.summary);
    assert_eq!(s.receiving(), Some(433_920_000), "receiving starts again");
    s.transmit(&princeton(), 433_920_000, None).expect("sent");
    let _ = s.stop_rx();
    let log = log.lock().unwrap();
    assert_eq!(log.tx_devices, ["1"]);
    assert!(log.commands.iter().any(|c| c == "subghz rx 433920000 1"));
    let before_tx = log.commands.iter().position(|c| c.starts_with("subghz tx_from_file")).unwrap();
    assert!(log.commands[..before_tx].iter().all(|c| !c.starts_with("subghz tx_from_file")));
    assert!(log.commands.iter().filter(|c| *c == "subghz rx_raw 433920000").count() >= 2, "{:?}", log.commands);
    assert!(!log.crashed);
}

/// No driver on the SD card: no command asks for radio 1, sending stays on the built-in radio, and
/// the report says why; the probe's lines have the firmware but not the Flipper's name or ID.
#[test]
fn without_its_driver_the_external_radio_is_never_asked_for() {
    let (mut fake, log, _) = FakeFlipper::new(Vec::new());
    fake.module = true;
    let mut s = FlipperSession::open(fake).unwrap();
    let report = s.use_radio(true).unwrap();
    assert_eq!((report.rx, report.tx), (0, 0));
    assert!(report.summary.contains("driver is not on the SD card"), "{}", report.summary);
    s.transmit(&princeton(), 433_920_000, None).expect("sent");
    let probe = s.probe().unwrap();
    let text = probe.report.join("\n");
    assert!(text.contains("Momentum mntm-009 (dev, 1a2b3c4)"), "{text}");
    assert!(!text.contains("Kitty") && !text.contains("0123456789ABCDEF"), "{text}");
    let log = log.lock().unwrap();
    assert!(!log.commands.iter().any(|c| c.starts_with("subghz rx ") && c.ends_with(" 1")), "{:?}", log.commands);
    assert_eq!(log.tx_devices, ["0"]);
    assert!(!log.crashed);
}

/// A receive preset (Settings, FLIPPER ZERO), as desktop KAT's `flipper_preset`: doctor-firmware's
/// `rx_raw` takes it, and an FM one decodes FSK; a firmware whose `rx_raw` takes none receives with
/// its own AM, and says why when FM was asked for.
#[test]
fn a_receive_preset_goes_to_doctor_firmwares_rx_raw() {
    let (pulses, _) = stream_with_a_press();
    let (mut fake, log, _) = FakeFlipper::new(rx_raw_text(&pulses));
    fake.doctor = true;
    let mut s = FlipperSession::open(fake).unwrap();
    let start = s.start_rx(433_920_000, Some("F4")).unwrap();
    assert_eq!((start.preset.as_deref(), start.fm, start.notice.as_deref()), (Some("F4"), true, None));
    // A transmission pauses it, and it resumes with the same preset.
    s.transmit(&[1170, -390, 390, -1170], 433_920_000, None).unwrap();
    s.stop_rx();
    let commands = log.lock().unwrap().commands.clone();
    assert_eq!(commands.iter().filter(|c| *c == "subghz rx_raw 433920000 0 F4").count(), 2, "{commands:?}");
    assert_eq!(commands.iter().filter(|c| *c == "subghz rx_raw kat").count(), 1, "asked once: {commands:?}");
    // A name its rx_raw lacks (F3 lives in setting_user) is refused in its words.
    let e = s.start_rx(433_920_000, Some("F3")).unwrap_err().to_string();
    assert!(e.contains("rx_raw 433920000 0 F3") && e.contains("no receive preset F3") && e.contains("setting_user"), "{e}");
    assert!(s.start_rx(433_920_000, Some("FM999")).is_err(), "not a preset KAT knows");

    let (fake, log, _) = FakeFlipper::new(rx_raw_text(&pulses));
    let mut s = FlipperSession::open(fake).unwrap();
    let start = s.start_rx(433_920_000, Some("F4")).unwrap();
    assert_eq!((start.preset.as_deref(), start.fm), (None, false));
    assert!(
        start.notice.as_deref().is_some_and(|n| n.contains("doctor-firmware") && n.contains("0.14") && n.contains("Unleashed")),
        "{start:?}"
    );
    // Another AM preset is the firmware's own AM too, and said so.
    let start = s.start_rx(433_920_000, Some("AM270")).unwrap();
    assert_eq!((start.preset.as_deref(), start.fm), (None, false));
    assert!(start.notice.as_deref().is_some_and(|n| n.contains("own AM, not AM270")), "{start:?}");
    let received = receive_all(&mut s);
    assert!(received.iter().any(is_princeton), "the firmware's own AM receives");
    assert!(log.lock().unwrap().commands.iter().all(|c| !c.contains("F4")));
}

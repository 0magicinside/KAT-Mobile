// Elonics E4000 tuner driver: a Rust port of librtlsdr's tuner_e4k.c and of the E4000 glue in
// librtlsdr.c (the gain table and the mixer threshold of e4000_set_gain), adapted to KAT Mobile's
// Tuner trait (register access through Device::i2c_write / i2c_read, gain through TunerGain).
//
// (C) 2011-2012 by Harald Welte <laforge@gnumonks.org>
// (C) 2012 by Sylvain Munaut <tnt@246tNt.com>
// (C) 2012 by Hoernchen <la@tfc-server.de>
// librtlsdr glue: Copyright (C) 2012 Steve Markgraf <steve@steve-m.de>
//
// Rust port: Copyright (C) 2026 KAT Mobile contributors
//
// This program is free software; you can redistribute it and/or modify it under the terms of the
// GNU General Public License as published by the Free Software Foundation; either version 2 of
// the License, or (at your option) any later version.
//
// This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
// without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See
// the GNU General Public License for more details (native/src/rtlsdr/COPYING).
//
// SPDX-License-Identifier: GPL-2.0-or-later

use super::{Tuner, TunerGain, TunerInfo};
use super::super::device::Device;
use super::super::error::Result;
use super::super::error::RtlsdrError::RtlsdrErr;

// ---------------------------------------------------------------------------
// I2C address and identification
// ---------------------------------------------------------------------------

pub const E4000_TUNER_ID: &str = "e4000";

pub const E4000_TUNER_INFO: TunerInfo = TunerInfo {
    id: E4000_TUNER_ID,
    name: "Elonics E4000",
    i2c_addr: 0xc8,
    check_addr: 0x02,
    check_val: 0x40,
};

// ---------------------------------------------------------------------------
// Register addresses
// ---------------------------------------------------------------------------

const REG_MASTER1: u8 = 0x00;
const REG_SYNTH1: u8 = 0x07;
const REG_SYNTH3: u8 = 0x09;
const REG_SYNTH4: u8 = 0x0a;
const REG_SYNTH5: u8 = 0x0b;
const REG_SYNTH7: u8 = 0x0d;
const REG_FILT1: u8 = 0x10;
const REG_FILT2: u8 = 0x11;
const REG_FILT3: u8 = 0x12;
const REG_GAIN1: u8 = 0x14;
const REG_GAIN2: u8 = 0x15;
const REG_GAIN3: u8 = 0x16;
const REG_GAIN4: u8 = 0x17;
const REG_AGC1: u8 = 0x1a;
const REG_AGC4: u8 = 0x1d;
const REG_AGC5: u8 = 0x1e;
const REG_AGC6: u8 = 0x1f;
const REG_AGC7: u8 = 0x20;
const REG_AGC11: u8 = 0x24;
const REG_DC5: u8 = 0x2d;
const REG_DCTIME1: u8 = 0x70;
const REG_DCTIME2: u8 = 0x71;
const REG_BIAS: u8 = 0x78;
const REG_CLKOUT_PWDN: u8 = 0x7a;
const REG_REF_CLK: u8 = 0x06;
const REG_CLK_INP: u8 = 0x05;

// ---------------------------------------------------------------------------
// Register bit masks and values
// ---------------------------------------------------------------------------

const MASTER1_RESET: u8 = 1 << 0;
const MASTER1_NORM_STBY: u8 = 1 << 1;
const MASTER1_POR_DET: u8 = 1 << 2;

const FILT3_DISABLE: u8 = 1 << 5;

const AGC1_MOD_MASK: u8 = 0x0f;
const AGC7_MIX_GAIN_AUTO: u8 = 1 << 0;
const ENH_GAIN_MASK: u8 = 0x07;

const CLKOUT_DISABLE: u8 = 0x96;

const AGC_MOD_SERIAL: u8 = 0x00;
const AGC_MOD_IF_SERIAL_LNA_AUTON: u8 = 0x09;

// ---------------------------------------------------------------------------
// PLL constants
// ---------------------------------------------------------------------------

const PLL_Y: u64 = 65536;
const FOSC_MIN: u32 = 16_000_000;
const FOSC_MAX: u32 = 30_000_000;

const BAND_VHF2_MAX: u32 = 140_000_000;
const BAND_VHF3_MAX: u32 = 350_000_000;
const BAND_UHF_MAX: u32 = 1_135_000_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
enum Band {
    Vhf2 = 0,
    Vhf3 = 1,
    Uhf = 2,
    L = 3,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(usize)]
enum IfFilter {
    Mix = 0,
    Chan = 1,
    Rc = 2,
}

/// Describes a bit field within a register (reg, shift, width).
struct RegField {
    reg: u8,
    shift: u8,
    width: u8,
}

/// Bit-width to mask lookup: `WIDTH_MASK[n]` = (1 << n) - 1.
const WIDTH_MASK: [u8; 9] = [0, 1, 3, 7, 0x0f, 0x1f, 0x3f, 0x7f, 0xff];

/// PLL divider settings entry.
struct PllSettings {
    freq_khz: u32,
    reg_synth7: u8,
    mult: u8,
}

/// PLL divider table, ordered by ascending maximum frequency.
const PLL_VARS: [PllSettings; 10] = [
    PllSettings { freq_khz: 72_400, reg_synth7: (1 << 3) | 7, mult: 48 },
    PllSettings { freq_khz: 81_200, reg_synth7: (1 << 3) | 6, mult: 40 },
    PllSettings { freq_khz: 108_300, reg_synth7: (1 << 3) | 5, mult: 32 },
    PllSettings { freq_khz: 162_500, reg_synth7: (1 << 3) | 4, mult: 24 },
    PllSettings { freq_khz: 216_600, reg_synth7: (1 << 3) | 3, mult: 16 },
    PllSettings { freq_khz: 325_000, reg_synth7: (1 << 3) | 2, mult: 12 },
    PllSettings { freq_khz: 350_000, reg_synth7: (1 << 3) | 1, mult: 8 },
    PllSettings { freq_khz: 432_000, reg_synth7: (0 << 3) | 3, mult: 8 },
    PllSettings { freq_khz: 667_000, reg_synth7: (0 << 3) | 2, mult: 6 },
    PllSettings { freq_khz: 1_200_000, reg_synth7: (0 << 3) | 1, mult: 4 },
];

// ---------------------------------------------------------------------------
// RF filter center frequency tables
// ---------------------------------------------------------------------------

const RF_FILT_CENTER_UHF: [u32; 16] = [
    360_000_000, 380_000_000, 405_000_000, 425_000_000, 450_000_000, 475_000_000,
    505_000_000, 540_000_000, 575_000_000, 615_000_000, 670_000_000, 720_000_000,
    760_000_000, 840_000_000, 890_000_000, 970_000_000,
];

const RF_FILT_CENTER_L: [u32; 16] = [
    1_300_000_000, 1_320_000_000, 1_360_000_000, 1_410_000_000, 1_445_000_000, 1_460_000_000,
    1_490_000_000, 1_530_000_000, 1_560_000_000, 1_590_000_000, 1_640_000_000, 1_660_000_000,
    1_680_000_000, 1_700_000_000, 1_720_000_000, 1_750_000_000,
];

// ---------------------------------------------------------------------------
// IF filter bandwidth tables
// ---------------------------------------------------------------------------

const MIX_FILTER_BW: [u32; 16] = [
    27_000_000, 27_000_000, 27_000_000, 27_000_000, 27_000_000, 27_000_000, 27_000_000, 27_000_000,
    4_600_000, 4_200_000, 3_800_000, 3_400_000, 3_300_000, 2_700_000, 2_300_000, 1_900_000,
];

const IFRC_FILTER_BW: [u32; 16] = [
    21_400_000, 21_000_000, 17_600_000, 14_700_000, 12_400_000, 10_600_000, 9_000_000, 7_700_000,
    6_400_000, 5_300_000, 4_400_000, 3_400_000, 2_600_000, 1_800_000, 1_200_000, 1_000_000,
];

const IFCH_FILTER_BW: [u32; 32] = [
    5_500_000, 5_300_000, 5_000_000, 4_800_000, 4_600_000, 4_400_000, 4_300_000, 4_100_000,
    3_900_000, 3_800_000, 3_700_000, 3_600_000, 3_400_000, 3_300_000, 3_200_000, 3_100_000,
    3_000_000, 2_950_000, 2_900_000, 2_800_000, 2_750_000, 2_700_000, 2_600_000, 2_550_000,
    2_500_000, 2_450_000, 2_400_000, 2_300_000, 2_280_000, 2_240_000, 2_200_000, 2_150_000,
];

const IF_FILTER_FIELDS: [RegField; 3] = [
    RegField { reg: REG_FILT2, shift: 4, width: 4 },
    RegField { reg: REG_FILT3, shift: 0, width: 5 },
    RegField { reg: REG_FILT2, shift: 0, width: 4 },
];

// ---------------------------------------------------------------------------
// IF stage gain tables
// ---------------------------------------------------------------------------

const IF_STAGE1_GAIN: [i8; 2] = [-3, 6];
const IF_STAGE23_GAIN: [i8; 4] = [0, 3, 6, 9];
const IF_STAGE4_GAIN: [i8; 4] = [0, 1, 2, 2];
const IF_STAGE56_GAIN: [i8; 8] = [3, 6, 9, 12, 15, 15, 15, 15];

const IF_STAGE_GAIN_REGS: [RegField; 7] = [
    RegField { reg: 0, shift: 0, width: 0 }, // stage 0 unused
    RegField { reg: REG_GAIN3, shift: 0, width: 1 },
    RegField { reg: REG_GAIN3, shift: 1, width: 2 },
    RegField { reg: REG_GAIN3, shift: 3, width: 2 },
    RegField { reg: REG_GAIN3, shift: 5, width: 2 },
    RegField { reg: REG_GAIN4, shift: 0, width: 3 },
    RegField { reg: REG_GAIN4, shift: 3, width: 3 },
];

// ---------------------------------------------------------------------------
// LNA gain table
// ---------------------------------------------------------------------------

/// LNA gain table: pairs of (gain in tenths of dB, register value).
const LNA_GAIN: [(i32, u8); 13] = [
    (-50, 0), (-25, 1), (0, 4), (25, 5), (50, 6), (75, 7), (100, 8),
    (125, 9), (150, 10), (175, 11), (200, 12), (250, 13), (300, 14),
];
const LNA_GAIN_MASK: u8 = 0x0f;

// ---------------------------------------------------------------------------
// Mixer gain constants
// ---------------------------------------------------------------------------

const MIXER_GAIN_4DB: i8 = 4;
const MIXER_GAIN_12DB: i8 = 12;
/// Mixer gain threshold for `set_gain` (tenths of dB): above this, use 12 dB.
const MIXER_GAIN_THRESH: i32 = 340;
const MAX_LNA_GAIN: i32 = 300;

/// Supported gain values in tenths of dB, matching librtlsdr `e4k_gains[]`.
const E4K_GAINS: [i32; 14] = [
    -10, 15, 40, 65, 90, 115, 140, 165, 190, 215, 240, 290, 340, 420,
];

// ---------------------------------------------------------------------------
// Magic init register writes
// ---------------------------------------------------------------------------

const MAGIC_INIT_REGS: [(u8, u8); 8] = [
    (0x7e, 0x01),
    (0x7f, 0xfe),
    (0x82, 0x00),
    (0x86, 0x50), // polarity A
    (0x87, 0x20),
    (0x88, 0x01),
    (0x9f, 0x7f),
    (0xa0, 0x07),
];

const INIT_AGC4_HIGH_THRESH: u8 = 0x10;
const INIT_AGC5_LOW_THRESH: u8 = 0x04;
const INIT_AGC6_LNA_CALIB: u8 = 0x1a;
const INIT_IF_FILTER_MIX_BW: u32 = 1_900_000;
const INIT_IF_FILTER_RC_BW: u32 = 1_000_000;
const INIT_IF_FILTER_CHAN_BW: u32 = 2_150_000;
const INIT_IF_GAIN_STAGE1: i8 = 6;
const INIT_IF_GAIN_STAGES_2_4: i8 = 0;
const INIT_IF_GAIN_STAGES_5_6: i8 = 9;

// ---------------------------------------------------------------------------
// PLL parameters
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy)]
struct PllParams {
    /// Oscillator frequency in Hz.
    fosc: u32,
    /// Actual tuned LO frequency in Hz.
    flo: u32,
    /// Integer part of VCO multiplier.
    z: u8,
    /// Fractional part of VCO multiplier.
    x: u16,
    /// REG_SYNTH7 register value.
    r_idx: u8,
}

// ---------------------------------------------------------------------------
// E4000 tuner driver
// ---------------------------------------------------------------------------

/// Elonics E4000 tuner driver (RTL2832U + E4000, e.g. the original RTL-SDR V1 dongle).
#[derive(Debug)]
pub struct E4k {
    pub info: TunerInfo,
    xtal: u32,
    pll: PllParams,
    band: Band,
}

impl E4k {
    pub fn new() -> E4k {
        E4k {
            info: E4000_TUNER_INFO,
            // The RTL2832U's usual 28.8 MHz crystal until set_xtal_freq says otherwise (as desktop
            // KAT's port): a 0 crystal would make compute_pll_params refuse every frequency.
            xtal: 28_800_000,
            pll: PllParams { fosc: 28_800_000, flo: 0, z: 0, x: 0, r_idx: 0 },
            band: Band::Vhf2,
        }
    }

    // -----------------------------------------------------------------------
    // Low-level I2C register access
    // -----------------------------------------------------------------------

    fn write_reg(&self, handle: &Device, reg: u8, val: u8) -> Result<()> {
        handle.i2c_write(u16::from(self.info.i2c_addr), &[reg, val])?;
        Ok(())
    }

    fn read_reg(&self, handle: &Device, reg: u8) -> Result<u8> {
        handle.i2c_write(u16::from(self.info.i2c_addr), &[reg])?;
        let mut data = [0u8; 1];
        handle.i2c_read(u16::from(self.info.i2c_addr), &mut data, 1)?;
        Ok(data[0])
    }

    /// Read-modify-write masked bits inside a register (`e4k_reg_set_mask`: no write when the
    /// masked bits already equal `val`, compared unmasked as the C does).
    fn reg_set_mask(&self, handle: &Device, reg: u8, mask: u8, val: u8) -> Result<()> {
        let tmp = self.read_reg(handle, reg)?;
        if (tmp & mask) == val {
            return Ok(());
        }
        self.write_reg(handle, reg, (tmp & !mask) | (val & mask))
    }

    /// `e4k_field_write`: a read that only checks the tuner answers, then the masked write.
    fn field_write(&self, handle: &Device, field: &RegField, val: u8) -> Result<()> {
        self.read_reg(handle, field.reg)?;
        let mask = WIDTH_MASK[field.width as usize] << field.shift;
        self.reg_set_mask(handle, field.reg, mask, val << field.shift)
    }

    // -----------------------------------------------------------------------
    // Filter control
    // -----------------------------------------------------------------------

    fn closest_arr_idx(arr: &[u32], freq: u32) -> usize {
        let mut best_idx = 0;
        let mut best_delta = u32::MAX;
        for (i, &center) in arr.iter().enumerate() {
            let delta = freq.abs_diff(center);
            if delta < best_delta {
                best_delta = delta;
                best_idx = i;
            }
        }
        best_idx
    }

    fn choose_rf_filter(band: Band, freq: u32) -> u8 {
        match band {
            Band::Vhf2 | Band::Vhf3 => 0,
            Band::Uhf => Self::closest_arr_idx(&RF_FILT_CENTER_UHF, freq) as u8,
            Band::L => Self::closest_arr_idx(&RF_FILT_CENTER_L, freq) as u8,
        }
    }

    fn rf_filter_set(&self, handle: &Device) -> Result<()> {
        let rc = Self::choose_rf_filter(self.band, self.pll.flo);
        self.reg_set_mask(handle, REG_FILT1, 0x0f, rc)
    }

    fn find_if_bw(filter: IfFilter, bw: u32) -> u8 {
        let arr: &[u32] = match filter {
            IfFilter::Mix => &MIX_FILTER_BW,
            IfFilter::Chan => &IFCH_FILTER_BW,
            IfFilter::Rc => &IFRC_FILTER_BW,
        };
        Self::closest_arr_idx(arr, bw) as u8
    }

    fn if_filter_bw_set(&self, handle: &Device, filter: IfFilter, bandwidth: u32) -> Result<()> {
        let bw_idx = Self::find_if_bw(filter, bandwidth);
        let field = &IF_FILTER_FIELDS[filter as usize];
        self.field_write(handle, field, bw_idx)
    }

    fn if_filter_chan_enable(&self, handle: &Device, on: bool) -> Result<()> {
        self.reg_set_mask(handle, REG_FILT3, FILT3_DISABLE, if on { 0 } else { FILT3_DISABLE })
    }

    // -----------------------------------------------------------------------
    // PLL / frequency control
    // -----------------------------------------------------------------------

    /// Compute PLL parameters for a target frequency. `None` if out of range.
    fn compute_pll_params(fosc: u32, intended_flo: u32) -> Option<PllParams> {
        if fosc < FOSC_MIN || fosc > FOSC_MAX {
            return None;
        }

        let mut r: u8 = 2;
        let mut r_idx: u8 = 0;

        // Above the largest table entry (~1.2 GHz), r/r_idx keep their
        // defaults (r=2, r_idx=0); matches upstream tuner_e4k.c. The
        // x_raw/z bound check below catches any resulting bad PLL params.
        let intended_flo_khz = intended_flo / 1000;
        for entry in &PLL_VARS {
            if intended_flo_khz < entry.freq_khz {
                r_idx = entry.reg_synth7;
                r = entry.mult;
                break;
            }
        }

        // 64-bit throughout: flo_max ~1.7GHz * r_max=48 overflows u32.
        let intended_fvco = u64::from(intended_flo) * u64::from(r);
        let z = intended_fvco / u64::from(fosc);
        let remainder = intended_fvco - u64::from(fosc) * z;
        let x_raw = (remainder * PLL_Y) / u64::from(fosc);
        if x_raw > u64::from(u16::MAX) || z > 255 {
            return None;
        }
        let x = x_raw as u16;

        let fvco = u64::from(fosc) * z + (u64::from(fosc) * u64::from(x)) / PLL_Y;
        let flo = (fvco / u64::from(r)) as u32;
        Some(PllParams { fosc, flo, z: z as u8, x, r_idx })
    }

    fn band_set(&mut self, handle: &Device, band: Band) -> Result<()> {
        match band {
            Band::Vhf2 | Band::Vhf3 | Band::Uhf => self.write_reg(handle, REG_BIAS, 3)?,
            Band::L => self.write_reg(handle, REG_BIAS, 0)?,
        }

        // Reset SYNTH1 band bits before writing to avoid a gap at 325-350 MHz.
        self.reg_set_mask(handle, REG_SYNTH1, 0x06, 0)?;
        self.reg_set_mask(handle, REG_SYNTH1, 0x06, (band as u8) << 1)?;

        self.band = band;
        Ok(())
    }

    fn tune_params(&mut self, handle: &Device, p: &PllParams) -> Result<()> {
        self.write_reg(handle, REG_SYNTH7, p.r_idx)?;
        self.write_reg(handle, REG_SYNTH3, p.z)?;
        self.write_reg(handle, REG_SYNTH4, (p.x & 0xff) as u8)?;
        self.write_reg(handle, REG_SYNTH5, (p.x >> 8) as u8)?;

        self.pll = *p;

        let band = if self.pll.flo < BAND_VHF2_MAX {
            Band::Vhf2
        } else if self.pll.flo < BAND_VHF3_MAX {
            Band::Vhf3
        } else if self.pll.flo < BAND_UHF_MAX {
            Band::Uhf
        } else {
            Band::L
        };
        self.band_set(handle, band)?;
        self.rf_filter_set(handle)?;
        Ok(())
    }

    // -----------------------------------------------------------------------
    // Gain control
    // -----------------------------------------------------------------------

    fn find_stage_gain(stage: u8, val: i8) -> Result<u8> {
        let arr: &[i8] = match stage {
            1 => &IF_STAGE1_GAIN,
            2 | 3 => &IF_STAGE23_GAIN,
            4 => &IF_STAGE4_GAIN,
            5 | 6 => &IF_STAGE56_GAIN,
            _ => return Err(RtlsdrErr(format!("E4K IF gain stage {stage} invalid (valid: 1..=6)"))),
        };
        for (i, &g) in arr.iter().enumerate() {
            if g == val {
                return Ok(i as u8);
            }
        }
        Err(RtlsdrErr(format!("E4K IF gain {val} dB not valid for stage {stage}")))
    }

    fn if_gain_set(&self, handle: &Device, stage: u8, value: i8) -> Result<()> {
        let idx = Self::find_stage_gain(stage, value)?;
        let field = &IF_STAGE_GAIN_REGS[stage as usize];
        let mask = WIDTH_MASK[field.width as usize] << field.shift;
        self.reg_set_mask(handle, field.reg, mask, idx << field.shift)
    }

    /// Set the LNA gain (tenths of dB), snapping to the closest table entry.
    /// `e4k_set_lna_gain`: only the LNA's own steps; any other gain fails, LNA untouched (the
    /// app sends a step of the tuner's gain list, see mobile_rtlsdr.rs `nearest_gain`).
    fn set_lna_gain(&self, handle: &Device, gain: i32) -> Result<()> {
        let &(_, reg_val) = LNA_GAIN
            .iter()
            .find(|&&(g, _)| g == gain)
            .ok_or_else(|| RtlsdrErr(format!("E4K: the LNA has no {gain} (tenths of a dB) step")))?;
        self.reg_set_mask(handle, REG_GAIN1, LNA_GAIN_MASK, reg_val)
    }

    fn mixer_gain_set(&self, handle: &Device, value: i8) -> Result<()> {
        let bit = match value {
            MIXER_GAIN_4DB => 0u8,
            MIXER_GAIN_12DB => 1u8,
            _ => return Err(RtlsdrErr(format!("E4K mixer gain {value} dB invalid (valid: 4 or 12)"))),
        };
        self.reg_set_mask(handle, REG_GAIN2, 1, bit)
    }

    /// Ports `e4000_set_gain_mode`: manual gain, or the tuner's own AGC.
    pub fn set_gain_mode(&self, handle: &Device, manual: bool) -> Result<()> {
        self.enable_manual_gain(handle, manual)
    }

    /// Ports `e4000_set_gain` (tenths of a dB): the mixer at 12 dB above 34 dB, else at 4 dB, and
    /// the LNA the rest (at most 30 dB); a gain the LNA has no step for fails, mixer untouched.
    pub fn set_gain_tenths(&self, handle: &Device, gain: i32) -> Result<()> {
        let mixgain: i8 = if gain > MIXER_GAIN_THRESH { MIXER_GAIN_12DB } else { MIXER_GAIN_4DB };
        let lna_gain = (gain - i32::from(mixgain) * 10).min(MAX_LNA_GAIN);
        self.set_lna_gain(handle, lna_gain)?;
        self.mixer_gain_set(handle, mixgain)
    }

    fn enable_manual_gain(&self, handle: &Device, manual: bool) -> Result<()> {
        if manual {
            self.reg_set_mask(handle, REG_AGC1, AGC1_MOD_MASK, AGC_MOD_SERIAL)?;
            self.reg_set_mask(handle, REG_AGC7, AGC7_MIX_GAIN_AUTO, 0)?;
        } else {
            // Each one, as the C (see `init`).
            let lna = self.reg_set_mask(handle, REG_AGC1, AGC1_MOD_MASK, AGC_MOD_IF_SERIAL_LNA_AUTON);
            let mixer = self.reg_set_mask(handle, REG_AGC7, AGC7_MIX_GAIN_AUTO, 1);
            let enhanced = self.reg_set_mask(handle, REG_AGC11, ENH_GAIN_MASK, 0);
            return lna.and(mixer).and(enhanced);
        }
        Ok(())
    }

    // -----------------------------------------------------------------------
    // Standby / magic init
    // -----------------------------------------------------------------------

    fn standby(&self, handle: &Device, enable: bool) -> Result<()> {
        self.reg_set_mask(
            handle,
            REG_MASTER1,
            MASTER1_NORM_STBY,
            if enable { 0 } else { MASTER1_NORM_STBY },
        )
    }

    fn magic_init(&self, handle: &Device) -> Result<()> {
        // All of them, as the C; the first error is returned.
        let mut first = Ok(());
        for &(reg, val) in &MAGIC_INIT_REGS {
            let written = self.write_reg(handle, reg, val);
            if first.is_ok() {
                first = written;
            }
        }
        first
    }
}

impl Default for E4k {
    fn default() -> Self {
        Self::new()
    }
}

impl Tuner for E4k {
    /// Exact port of `e4k_init`: every step runs, whatever the ones before it returned (librtlsdr looks
    /// at none, and the caller goes on after an error, as it does): one write that failed left the gains
    /// and filters unset, and the receiver deaf under "Reception is active". The first error is returned.
    fn init(&mut self, handle: &Device) -> Result<()> {
        // Dummy I2C read (will not be ACKed) — matches upstream warm-up read.
        let _ = self.read_reg(handle, 0);

        let mut first = Ok(());
        let mut step = |r: Result<()>| {
            if first.is_ok() {
                first = r;
            }
        };
        step(self.write_reg(handle, REG_MASTER1, MASTER1_RESET | MASTER1_NORM_STBY | MASTER1_POR_DET));
        step(self.write_reg(handle, REG_CLK_INP, 0x00));
        step(self.write_reg(handle, REG_REF_CLK, 0x00));
        step(self.write_reg(handle, REG_CLKOUT_PWDN, CLKOUT_DISABLE));

        step(self.magic_init(handle));

        step(self.write_reg(handle, REG_AGC4, INIT_AGC4_HIGH_THRESH));
        step(self.write_reg(handle, REG_AGC5, INIT_AGC5_LOW_THRESH));
        step(self.write_reg(handle, REG_AGC6, INIT_AGC6_LNA_CALIB));

        step(self.reg_set_mask(handle, REG_AGC1, AGC1_MOD_MASK, AGC_MOD_SERIAL));
        step(self.reg_set_mask(handle, REG_AGC7, AGC7_MIX_GAIN_AUTO, 0));

        // Auto-gain as default.
        step(self.enable_manual_gain(handle, false));

        step(self.if_gain_set(handle, 1, INIT_IF_GAIN_STAGE1));
        step(self.if_gain_set(handle, 2, INIT_IF_GAIN_STAGES_2_4));
        step(self.if_gain_set(handle, 3, INIT_IF_GAIN_STAGES_2_4));
        step(self.if_gain_set(handle, 4, INIT_IF_GAIN_STAGES_2_4));
        step(self.if_gain_set(handle, 5, INIT_IF_GAIN_STAGES_5_6));
        step(self.if_gain_set(handle, 6, INIT_IF_GAIN_STAGES_5_6));

        step(self.if_filter_bw_set(handle, IfFilter::Mix, INIT_IF_FILTER_MIX_BW));
        step(self.if_filter_bw_set(handle, IfFilter::Rc, INIT_IF_FILTER_RC_BW));
        step(self.if_filter_bw_set(handle, IfFilter::Chan, INIT_IF_FILTER_CHAN_BW));
        step(self.if_filter_chan_enable(handle, true));

        // Disable time-variant DC correction and LUT.
        step(self.reg_set_mask(handle, REG_DC5, 0x03, 0));
        step(self.reg_set_mask(handle, REG_DCTIME1, 0x03, 0));
        step(self.reg_set_mask(handle, REG_DCTIME2, 0x03, 0));

        first
    }

    fn get_info(&self) -> Result<TunerInfo> {
        Ok(self.info)
    }

    fn get_gains(&self) -> Result<Vec<i32>> {
        Ok(E4K_GAINS.to_vec())
    }

    fn read_gain(&self, _handle: &Device) -> Result<i32> {
        // Upstream tuner_e4k.c has no gain readback path; mirrored by
        // librtlsdr's rtlsdr_get_tuner_gain(), which reports the last
        // value set through set_gain rather than reading it back.
        Ok(0)
    }

    /// `e4000_set_gain_mode` (auto), or `e4000_set_gain_mode` (manual) then `e4000_set_gain`.
    fn set_gain(&mut self, handle: &Device, mode: TunerGain) -> Result<()> {
        match mode {
            TunerGain::Auto => self.set_gain_mode(handle, false),
            TunerGain::Manual(gain) => {
                self.set_gain_mode(handle, true)?;
                self.set_gain_tenths(handle, gain)
            }
        }
    }

    /// Ports `e4k_tune_freq`.
    fn set_freq(&mut self, handle: &Device, freq: u32) -> Result<()> {
        let p = Self::compute_pll_params(self.pll.fosc, freq)
            .ok_or_else(|| RtlsdrErr(format!("E4K: no valid PLL combination for {freq} Hz")))?;

        self.tune_params(handle, &p)?;

        let synth1 = self.read_reg(handle, REG_SYNTH1)?;
        if synth1 & 0x01 == 0 {
            return Err(RtlsdrErr(format!("E4K PLL did not lock at {freq} Hz")));
        }
        Ok(())
    }

    /// Ports `e4000_set_bw`. The E4000 has no separate IF stage, so the
    /// digital mixer offset (`get_if_freq`) is always 0.
    fn set_bandwidth(&mut self, handle: &Device, bw: u32, _rate: u32) -> Result<()> {
        self.if_filter_bw_set(handle, IfFilter::Mix, bw)?;
        self.if_filter_bw_set(handle, IfFilter::Rc, bw)?;
        self.if_filter_bw_set(handle, IfFilter::Chan, bw)?;
        Ok(())
    }

    fn get_if_freq(&self) -> Result<u32> {
        Ok(0)
    }

    fn get_xtal_freq(&self) -> Result<u32> {
        Ok(self.xtal)
    }

    fn set_xtal_freq(&mut self, freq: u32) -> Result<()> {
        self.xtal = freq;
        self.pll.fosc = freq;
        Ok(())
    }

    /// Ports `e4000_exit`, which calls `e4k_standby(e4k, 1)`.
    fn exit(&mut self, handle: &Device) -> Result<()> {
        self.standby(handle, true)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_i2c_addr() {
        assert_eq!(E4000_TUNER_INFO.i2c_addr, 0xc8);
    }

    #[test]
    fn test_check_val() {
        assert_eq!(E4000_TUNER_INFO.check_val, 0x40);
    }

    #[test]
    fn test_check_addr() {
        assert_eq!(E4000_TUNER_INFO.check_addr, 0x02);
    }

    #[test]
    fn test_gains_sorted() {
        for w in E4K_GAINS.windows(2) {
            assert!(w[0] < w[1]);
        }
    }

    #[test]
    fn test_gains_count() {
        assert_eq!(E4K_GAINS.len(), 14);
    }

    #[test]
    fn test_compute_pll_params_valid() {
        let params = E4k::compute_pll_params(28_800_000, 100_000_000);
        assert!(params.is_some());
        let p = params.unwrap();
        assert_eq!(p.fosc, 28_800_000);
        assert!(p.flo.abs_diff(100_000_000) < 100_000);
    }

    #[test]
    fn test_compute_pll_params_invalid_fosc() {
        assert!(E4k::compute_pll_params(10_000_000, 100_000_000).is_none());
        assert!(E4k::compute_pll_params(40_000_000, 100_000_000).is_none());
    }

    #[test]
    fn test_find_stage_gain_valid() {
        assert_eq!(E4k::find_stage_gain(1, -3).unwrap(), 0);
        assert_eq!(E4k::find_stage_gain(1, 6).unwrap(), 1);
        assert_eq!(E4k::find_stage_gain(2, 0).unwrap(), 0);
        assert_eq!(E4k::find_stage_gain(2, 9).unwrap(), 3);
    }

    #[test]
    fn test_find_stage_gain_invalid() {
        assert!(E4k::find_stage_gain(0, 0).is_err());
        assert!(E4k::find_stage_gain(7, 0).is_err());
    }

    #[test]
    fn test_band_boundaries() {
        assert_eq!(BAND_VHF2_MAX, 140_000_000);
        assert_eq!(BAND_VHF3_MAX, 350_000_000);
        assert_eq!(BAND_UHF_MAX, 1_135_000_000);
    }
}

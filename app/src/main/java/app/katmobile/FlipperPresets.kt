package app.katmobile

/**
 * The receive presets a Flipper Zero offers KAT Mobile, by desktop KAT's names
 * (`native/src/radio/preset.rs`, the same list as native `mobile_ble.rs` `RX_PRESETS_AM` /
 * `RX_PRESETS_FM`): a CC1101 register set. A remote is read only with a preset near its own
 * modulation; a Ford or Jaguar Land Rover key (2-FSK ±14 kHz) is lost on FM238 (±2.4 kHz).
 *
 * Over Bluetooth KAT Pocket Remote 0.14 loads any of them, on either firmware. Over USB
 * doctor-firmware's `rx_raw` takes them by name (F3, F2 and Honda1 only when its SD card's
 * `subghz/assets/setting_user` has them); the other firmwares receive with their own AM.
 */
object FlipperPresets {
    val AM=listOf("AM650","AM270","AM101")
    val FM=listOf("FM238","FM476","F4","F3","F2","Honda1","FM12K","FM20K")

    /** What the preset is and the remotes it reads (desktop KAT's docs/transmit.md). */
    fun hint(name:String)=when(name){
        "AM650"->"OOK, 650 kHz filter"
        "AM270"->"OOK, 270 kHz filter"
        "AM101"->"OOK, 101 kHz filter"
        "FM238"->"2-FSK ±2.4 kHz"
        "FM476"->"2-FSK ±47.6 kHz · Kia, Hyundai, Suzuki"
        "F4"->"2-FSK ±14.3 kHz · Ford, Jaguar Land Rover, Honda V2"
        "F3"->"2-FSK ±31.7 kHz · PSA, Hörmann BiSecur"
        "F2"->"2-FSK ±19.0 kHz · Mazda"
        "Honda1"->"2-FSK ±15.9 kHz · Honda"
        "FM12K"->"2-FSK ±12.7 kHz · Cardin S508"
        "FM20K"->"2-FSK ±12.7 kHz, 20 kBd · Mercedes"
        else->""
    }
    /** Over USB, doctor-firmware has these only from its SD card's `setting_user` (it ships `setting_user.example`). */
    val SETTING_USER=setOf("F3","F2","Honda1")
    fun label(name:String)="$name · ${hint(name)}"+if(name in SETTING_USER) " · USB: setting_user" else ""

    /** The preset one radio receives with. */
    fun single(s:RadioSettings)=if(s.flipperFm) s.flipperFmPreset else s.flipperAmPreset

    /** The preset a USB Flipper's `rx_raw` is asked for: none for AM650, the firmwares' own AM. */
    fun forUsb(s:RadioSettings)=single(s).takeUnless{it=="AM650"}

    /** A preset of either list by [name] in any case; doctor-firmware's FM14K has F4's modem settings. */
    fun named(name:String):String?{
        val n=name.trim()
        if(n.equals("FM14K",true))return "F4"
        return (AM+FM).firstOrNull{it.equals(n,true)}
    }
}

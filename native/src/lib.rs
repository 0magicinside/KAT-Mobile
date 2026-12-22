#![allow(dead_code,unused_imports,unused_variables)]
mod b64;
mod capture;
#[cfg(feature = "gpu")]
mod gpu;
mod protocols;
mod keystore;
mod storage {
    use std::path::PathBuf;
    use std::sync::RwLock;
    static CONFIG_DIR: RwLock<Option<PathBuf>> = RwLock::new(None);
    /// The app's key folder, set once from Kotlin ([`crate::use_config_dir`]). The user's recovered
    /// keys live here, as `~/.config/KAT/` holds them on the desktop; until it is set the core runs
    /// on its embedded keys only, as before.
    pub fn set_config_dir(dir: PathBuf) {
        *CONFIG_DIR.write().unwrap_or_else(|e| e.into_inner()) = Some(dir);
    }
    pub fn resolve_config_dir() -> Option<PathBuf> {
        CONFIG_DIR.read().unwrap_or_else(|e| e.into_inner()).clone()
    }
}
mod radio {
    pub use demodulator::LevelDuration;
    pub mod preset;
    pub mod dsp;
    pub mod pipeline;
    pub mod tx;
    /// Desktop KAT's Flipper Zero console session and receive stream, unchanged (`mobile_flipper`).
    pub mod flipper_console;
    pub mod demodulator {
        #[derive(Debug,Clone,Copy,PartialEq,Eq)]
        pub struct LevelDuration {pub level:bool,pub duration_us:u32}
        impl LevelDuration {pub fn new(level:bool,duration_us:u32)->Self{Self{level,duration_us}}}
    }
}

mod mobile_rx;
pub use mobile_rx::{ReceiveSession,ReceiveOutput};
pub use radio::dsp::IqFormat;
pub mod rtlsdr;
pub mod mobile_rtlsdr;
pub mod mobile_flipper;
pub mod mobile_ble;
pub mod interop_fob;
fn plural(n:usize)->&'static str{if n==1{""}else{"s"}}
fn has_extension(path:&std::path::Path,extension:&str)->bool{
    path.extension().and_then(|s|s.to_str()).is_some_and(|s|s.eq_ignore_ascii_case(extension))
}

use std::sync::{Mutex,OnceLock};
use serde::Serialize;
use protocols::ProtocolRegistry;
use radio::demodulator::LevelDuration;

#[derive(Debug,Serialize)]
pub struct ProtocolEntry {pub name:String,pub rf:String,pub coding:String,pub format:String}

#[derive(Debug,Serialize)]
pub struct Recognition {pub name:String,pub bits:usize,pub integrity:String}

static ENGINE:OnceLock<Mutex<ProtocolRegistry>>=OnceLock::new();
fn engine()->&'static Mutex<ProtocolRegistry>{ENGINE.get_or_init(||Mutex::new(new_registry()))}

/// A registry with KAT's embedded keys loaded first, as desktop KAT loads them at start
/// (`App::new`): the Kia V3/V4, V5 and V6, VAG, PSA, Ford V1, BMW V3, Audi V3 and AUT64 decoders
/// decrypt with them, and their encoders encrypt with them.
pub(crate) fn new_registry()->ProtocolRegistry{
    static KEYS:std::sync::Once=std::sync::Once::new();
    KEYS.call_once(protocols::keys::load_keystore_from_embedded);
    ProtocolRegistry::new()
}

pub fn catalog()->Vec<ProtocolEntry>{
    let registry=engine().lock().unwrap_or_else(|e|e.into_inner());
    registry.list_protocols().into_iter().map(|name|{
        let info=protocols::protocol_info(name);
        ProtocolEntry{name:name.into(),rf:info.map(|i|format!("{:?}",i.rf)).unwrap_or_default(),
            coding:info.map(|i|format!("{:?}",i.encoding)).unwrap_or_default(),format:info.map(|i|i.encryption.to_string()).unwrap_or_default()}
    }).collect()
}

/// Format identity only: no keys, counters, serials or payloads ([mobile_tx::decode] has those).
pub fn identify(durations:&[i32],frequency:u64,fm:bool)->Result<Vec<Recognition>,String>{
    Ok(scan(durations,frequency,fm,false,false)?.into_iter().map(|(r,_,_)|r).collect())
}
pub fn identify_receive(durations:&[i32],frequency:u64,fm:bool)->Result<Vec<Recognition>,String>{
    Ok(scan(durations,frequency,fm,true,false)?.into_iter().map(|(r,_,_)|r).collect())
}
/// The protocols that read a burst, one per decoder: its identity, and the decode with the name
/// KAT gives the capture (the decode's display name, e.g. "KeeLoq (DoorHan)"). `key_search`: also
/// the PSA frames only its key search can decrypt (TEA; `PSA [unchecked]` from the adaptive AM
/// path), as PSA with "Key search pending" ([mobile_tx::key_search] confirms them; desktop's
/// `autobf`). Without it, as before: only what the decoders confirm on their own.
fn scan(durations:&[i32],frequency:u64,fm:bool,receive_path:bool,key_search:bool)->Result<Vec<(Recognition,String,protocols::DecodedSignal)>,String>{
    if durations.len()>32768||frequency>u32::MAX as u64{return Err("Input outside decoder bounds".into())}
    let mut pulses=Vec::with_capacity(durations.len());
    for &value in durations {
        let duration=value.unsigned_abs();
        if duration==0||duration>60_000_000{return Err("Invalid pulse".into())}
        pulses.push(LevelDuration::new(value>0,duration));
    }
    let mut registry=engine().lock().unwrap_or_else(|e|e.into_inner());
    registry.set_auto_key_search(key_search);
    let modulation=Some(if fm{capture::RfModulation::FM}else{capture::RfModulation::AM});
    let decoded=if receive_path{registry.process_signal_stream_path(&pulses,frequency as u32,modulation)}else{registry.process_signal_stream_rf(&pulses,frequency as u32,modulation)};
    let mut results:Vec<(Recognition,String,protocols::DecodedSignal)>=Vec::new();
    for (name,data,_) in decoded {
        // Its check is the key search, which the app runs: an undecrypted TEA frame can pass no other.
        let search=key_search&&protocols::psa_needs_key_search(&name,data.serial,data.data,data.extra);
        if name.contains("unchecked")&&!search{continue}
        // The listed name is the decoder's; the manufacturer or key in a display name stays in the decode.
        let canonical=if search{"PSA".to_string()}else{protocols::protocol_info(&name).map(|i|i.decoder.to_string())
            .unwrap_or_else(||name.split(" (").next().unwrap_or("Unknown").to_string())};
        if canonical.contains("unchecked"){continue}
        let checksum=protocols::has_checksum_for(&name,data.data_count_bit,data.extra);
        if checksum&&!data.crc_valid&&!search{continue}
        if let Some((_,known,kept))=results.iter_mut().find(|(r,_,_)|r.name==canonical){
            // A later press of the same remote (a recording of several, which the app lists as one entry):
            // its code is the one to go on from. "Send next code" went on from the first press, with a code
            // the remote had sent itself since.
            if *known==name&&kept.serial==data.serial&&registry.get(&name).is_some_and(|p|p.advances(kept,&data)){*kept=data}
            continue
        }
        results.push((Recognition{name:canonical,bits:data.data_count_bit,
            integrity:if search{"Key search pending"}else if checksum{"CRC/check OK"}else{"Format match; no checksum"}.into()},name,data));
        if results.len()==16{break}
    }
    Ok(results)
}

pub mod mobile_tx;
pub mod mobile_recover;

use jni::{JNIEnv,objects::{JClass,JIntArray,JString},sys::{jstring,jlong,jboolean}};

/// Point the core at the app's key folder and load the user's recovered keys from it — the KeeLoq
/// magic-serial keys, HiTag2 keys, FAAC SLH seeds and JLR car keys that key recovery saves — as
/// desktop KAT loads them at startup (`App::new`). The embedded keystore is in place first. Returns
/// a one-line status (what was loaded) for the app's log.
pub fn use_config_dir(dir: std::path::PathBuf) -> String {
    // Ensure the embedded keystore is loaded before the user's keys (the shared registry does this
    // once); a user key never shadows an embedded one, and decoders read the live keystore.
    let _ = engine();
    storage::set_config_dir(dir.clone());
    let loaded: Vec<String> = [
        keystore::load_user_keystore(&dir),
        protocols::hitag2_keys::load(&dir),
        keystore::load_faac_slh_seeds(&dir),
        keystore::load_jlr_keys(&dir),
    ]
    .into_iter()
    .flatten()
    .collect();
    if loaded.is_empty() {
        format!("Key folder {} (no saved keys yet)", dir.display())
    } else {
        loaded.join("; ")
    }
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeDecoder_nativeSetConfigDir(mut env:JNIEnv,_class:JClass,dir:JString)->jstring{
    let path:String=match env.get_string(&dir){Ok(s)=>s.into(),Err(_)=>return std::ptr::null_mut()};
    let msg=std::panic::catch_unwind(||use_config_dir(std::path::PathBuf::from(path)))
        .unwrap_or_else(|_|"Could not load the key folder".to_string());
    env.new_string(msg).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeDecoder_nativeCatalog(env:JNIEnv,_class:JClass)->jstring{
    let json=serde_json::to_string(&catalog()).unwrap_or_else(|_|"[]".into());
    env.new_string(json).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeDecoder_nativeIdentify(env:JNIEnv,_class:JClass,input:JIntArray,frequency:jlong,fm:jboolean,receive_path:jboolean)->jstring{
    let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
        let len=env.get_array_length(&input).map_err(|e|e.to_string())? as usize;
        if len>32768||frequency<0{return Err("Invalid input".to_string())}
        let mut values=vec![0i32;len];env.get_int_array_region(&input,0,&mut values).map_err(|e|e.to_string())?;
        if receive_path!=0{identify_receive(&values,frequency as u64,fm!=0)}else{identify(&values,frequency as u64,fm!=0)}
    })).unwrap_or_else(|_|Err("Decoder input was rejected".into()));
    let json=match result{Ok(found)=>serde_json::to_string(&found).unwrap_or_else(|_|"[]".into()),Err(_)=>"[]".into()};
    env.new_string(json).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_app_katmobile_NativeDecoder_nativeReset(_env:JNIEnv,_class:JClass){
    let mut registry=engine().lock().unwrap_or_else(|e|e.into_inner());
    *registry=new_registry();
}

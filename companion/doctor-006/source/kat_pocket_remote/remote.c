// SPDX-License-Identifier: GPL-3.0-or-later
#include <furi.h>
#include <furi_hal.h>
#include <bt/bt_service/bt.h>
#include <bt/bt_settings.h>
#include <services/serial_service.h>
#include <furi_ble/profile_interface.h>
#include <gap.h>
#include <ble/core/ble_defs.h>
#include <gui/gui.h>
#include <power/power_service/power.h>
#include <stdio.h>
#include <lib/subghz/devices/devices.h>
#include <toolbox/level_duration.h>
#include <stdatomic.h>
#include "kat_fast_led.h"
#include "kat_stream.h"
#include "remote_rx.h"
#include "kat_pocket_remote_icons.h"

#define HZ 433920000
// Measured against the original bench LED transmitter using the same HackRF.
#define LED_TX_HZ 433800000
#define LED_FRAME_COUNT 19
typedef struct {
    FuriHalBleProfileBase base;
    BleServiceSerial* svc;
} Profile;

typedef struct {
    uint8_t cmd;
    uint16_t frame[50];
} Request;

typedef struct {
    RemoteRx cloud;
    Bt* bt;
    Profile* profile;
    const SubGhzDevice* radio;
    ViewPort* view;
    FuriMessageQueue *keys, *requests;
    atomic_bool ready, receiving, transmitting, about, enabled, error;
    atomic_uint hits;
    atomic_uint unknown_groups;
    unsigned valid_edges;
    atomic_uint last_named_ms;
    atomic_bool heard_named;
    bool preview_enabled, collecting, pending, armed;
    int8_t threshold, peak;
    uint8_t counts[128], snapshot[64], pre, length;
    uint32_t tags[128], trigger_ms, rx_start_ms, last_sample_ms, preview_hz;
    uint8_t quiet;

    int32_t train[50];
    unsigned size, tx_index;
    uint32_t last_poll;
    atomic_uint rx_hz;
    uint32_t requested_hz;
    atomic_bool links;
    bool external;
    atomic_uint dual;
    const SubGhzDevice* internal;
    int8_t dual_peak[2];
    uint16_t dual_samples;
    uint32_t dual_origin, dual_snapshot_seq;
    bool led_preview, led_latched, led_delivered;
    uint16_t led_snapshot[50], led_readout[50];
    uint32_t led_end_ms;
    uint16_t last_frame[50];
    uint16_t tx_frame[50];
    uint8_t input_frame[104];
    size_t input_size;
    atomic_bool input_consumed;
    // Pulse streams for KAT Mobile's decoders: 0 the AM receiver (or the only one), 1 the FM one.
    KatStream stream[2];
    bool stream_wanted, fm_async;
    int8_t squelch;
    float dual_rssi[2];
    // Bluetooth transmit: the transmission KAT Mobile uploaded ('Y'), played by 'Z'.
    KatTx tx;
    uint32_t tx_hz;
    const char* tx_name; // the transmit preset, for the screen
    uint8_t tx_preset[KAT_TX_PRESET_MAX];
    // Receive presets ('C'): 0 the only receiver or Dual RX's AM one, 1 Dual RX's FM one.
    uint8_t rx_preset[KAT_RX_ROLES];
    uint8_t rx_image[KAT_RX_ROLES][KAT_RX_IMAGE_MAX];
    char rx_name[KAT_RX_ROLES][KAT_RX_NAME_MAX+1];
} Remote;

static const FuriHalBleProfileTemplate profile_template;
static FuriHalBleProfileBase* profile_open(void* ctx) {
    UNUSED(ctx);
    Profile* p=malloc(sizeof(Profile));
    p->base.config=&profile_template;
    p->svc=ble_svc_serial_start();
    return &p->base;
}
static void profile_close(FuriHalBleProfileBase* base) {
    Profile* p=(Profile*)base;
    ble_svc_serial_stop(p->svc);
    free(p);
}
static void profile_config(GapConfig* cfg, void* ctx) {
    // Serial GAP settings from thedoctorz/doctor-firmware, tag doctor-006,
    // targets/f7/ble_glue/profiles/serial_profile.c (GPL-3.0).
    UNUSED(ctx);
    *cfg=(GapConfig){
        .appearance_char=0x8600, .bonding_mode=true, .pairing_method=GapPairingPinCodeShow,
        .conn_param={.conn_int_min=6,.conn_int_max=12,.slave_latency=0,.supervisor_timeout=500}};
    cfg->adv_service.UUID_Type=UUID_TYPE_16;
    cfg->adv_service.Service_UUID_16=0x3080 | furi_hal_version_get_hw_color();
    memcpy(cfg->mac_address,furi_hal_version_get_ble_mac(),sizeof(cfg->mac_address));
    strlcpy(cfg->adv_name,furi_hal_version_get_ble_local_device_name_ptr(),sizeof(cfg->adv_name));
}
static const FuriHalBleProfileTemplate profile_template={
    .start=profile_open,.stop=profile_close,.get_gap_config=profile_config};

static uint16_t incoming(SerialServiceEvent event,void* ctx) {
    Remote* r=ctx;
    if(event.event==SerialServiceEventTypeDataReceived) {
        for(size_t i=0;i<event.data.size;i++) {
            uint8_t byte=event.data.buffer[i];
            if(r->input_size<3 && byte!=(uint8_t)"KP1"[r->input_size]) {
                r->input_size=(byte=='K')?1:0;
                continue;
            }
            r->input_frame[r->input_size++]=byte;
            if(r->input_size<4) continue;
            uint8_t cmd=r->input_frame[3];
            size_t needed=(cmd=='L'||cmd=='q'||cmd=='Y'||cmd=='Z'||cmd=='C')?104:(cmd=='F')?8:(cmd=='T'||cmd=='G')?6:(cmd=='V'||cmd=='A')?5:4;
            if(r->input_size==needed) {
                Request request={.cmd=cmd};
                if(needed>4) memcpy(request.frame,r->input_frame+4,needed-4);
                furi_message_queue_put(r->requests,&request,0);
                r->input_size=0;
            }
        }
        atomic_store(&r->input_consumed,true);
    }
    return 128;
}
// Store transition counts only. Each display column covers eight milliseconds.
static void finish_preview(Remote* r,uint32_t now) {
    if(!r->collecting) return;
    uint32_t first=r->trigger_ms/8-r->pre;
    uint32_t bins=r->pre+1+(now-r->trigger_ms)/8;
    r->length=MIN(bins,(uint32_t)r->pre+48);
    FURI_CRITICAL_ENTER();
    for(unsigned i=0;i<r->length;i++) {
        unsigned slot=(first+i)%128;
        r->snapshot[i]=(r->tags[slot]==first+i)?r->counts[slot]:0;
    }
    FURI_CRITICAL_EXIT();
    // Named LED frames already have their own recording; do not also label them unknown.
    uint32_t named_age=now-atomic_load(&r->last_named_ms);
    r->pending=(r->led_preview && r->led_latched) || !atomic_load(&r->heard_named) || named_age>now-r->trigger_ms+r->pre*8;
    r->collecting=false;
}

static void monitor_preview(Remote* r) {
    if(!r->preview_enabled || !atomic_load(&r->receiving)) return;
    uint32_t now=furi_get_tick();
    if(now-r->last_sample_ms<8) return;
    r->last_sample_ms=now;
    int8_t level=(int8_t)subghz_devices_get_rssi(r->radio);
    if(!r->pending && !r->collecting && r->armed && level>=r->threshold) {
        FURI_CRITICAL_ENTER();
        r->led_latched=false;
        if(r->led_preview && atomic_load(&r->heard_named) &&
           now-atomic_load(&r->last_named_ms)<=128) {
            memcpy(r->led_snapshot,r->last_frame,sizeof(r->led_snapshot));
            r->led_end_ms=atomic_load(&r->last_named_ms);
            r->led_latched=true;
        }
        r->collecting=true;
        FURI_CRITICAL_EXIT();
        r->armed=false;
        r->trigger_ms=now;
        r->preview_hz=atomic_load(&r->rx_hz);
        r->pre=MIN((now-r->rx_start_ms)/8,16u);
        r->peak=level;
    }
    if(r->collecting) {
        if(level>r->peak) r->peak=level;
        if(now-r->trigger_ms>=384) finish_preview(r,now);
    }
    if(level<=r->threshold-5) {
        if(r->quiet<3) r->quiet++;
        if(r->quiet>=3) r->armed=true;
    } else r->quiet=0;
}
// Bound the BLE preview to a 24-bit LED-style PWM envelope. Android identifies the protocol.
static bool led_pwm_frame(const int32_t* train) {
    if(train[48]<70 || train[48]>2000 || train[49]>-3000 || train[49]<-30000) return false;
    for(unsigned i=0;i<48;i+=2) {
        int32_t high=train[i], low=-train[i+1];
        if(high<50 || low<20 || high>2300 || low>2400) return false;
        int32_t period=high+low;
        if(period<370 || period>3200) return false;
        int32_t duty=100*high/period;
        if(duty<10 || (duty>40 && duty<60) || duty>90) return false;
    }
    return true;
}
// Called only after the Princeton PWM framing and duty checks.
static bool bench_lamp_frame(const int32_t* frame) {
    unsigned address=0;
    for(unsigned i=0;i<20;i++)
        address=(address<<1)|(frame[2*i]>-frame[2*i+1]);
    return address==(KAT_LED_WORD>>4) || address==(0x555403u>>4);
}
static void edge(bool high,uint32_t us,void* ctx) {
    Remote* r=ctx;
    kat_stream_capture(&r->stream[0],high,us);
    if(r->preview_enabled) {
        uint32_t bin=furi_get_tick()/8;
        unsigned slot=bin%128;
        if(r->tags[slot]!=bin){r->tags[slot]=bin;r->counts[slot]=0;}
        if(r->counts[slot]<255) r->counts[slot]++;
    }
    if(!high && us>=3000) {
        bool known=false;
        if(r->size==49) {
            r->train[49]=-(int32_t)MIN(us,30001u);
            if(led_pwm_frame(r->train)) {
                for(unsigned i=0;i<50;i++) r->last_frame[i]=abs(r->train[i]);
                if(r->led_preview && r->collecting && !r->led_latched) {
                    memcpy(r->led_snapshot,r->last_frame,sizeof(r->led_snapshot));
                    r->led_end_ms=furi_get_tick();
                    r->led_latched=true;
                }
                if(atomic_load(&r->cloud.active) &&
                   (!atomic_load(&r->heard_named) || furi_get_tick()-atomic_load(&r->last_named_ms)>220)) {
                    atomic_store(&r->cloud.event_tick,furi_get_tick());
                    unsigned press=atomic_load(&r->cloud.presses)+1;
                    unsigned slot=press%4;
                    r->cloud.wave[slot].press=0;
                    if(us<=UINT16_MAX && bench_lamp_frame(r->train)) {
                        memcpy(r->cloud.wave[slot].durations,r->last_frame,sizeof(r->last_frame));
                        r->cloud.wave[slot].durations[49]=(uint16_t)us;
                        r->cloud.wave[slot].press=press;
                    }
                    atomic_fetch_add(&r->cloud.presses,1);
                }
                known=true;
                atomic_store(&r->last_named_ms,furi_get_tick());
                atomic_store(&r->heard_named,true);
                atomic_fetch_add(&r->hits,1);
            }
        }
        if(!known && r->valid_edges>=12) atomic_fetch_add(&r->unknown_groups,1);
        r->valid_edges=0;
        r->size=0;
    } else if(r->size<50 && high==(r->size%2==0)) {
        r->train[r->size++]=high?(int32_t)us:-(int32_t)us;
    } else r->size=50;
    if(us>=80 && us<3000 && r->valid_edges<255) r->valid_edges++;
}
// Dual RX's FM receiver: its pulses only go to KAT Mobile's decoders.
static void edge_fm(bool high,uint32_t us,void* ctx) {
    kat_stream_capture(&((Remote*)ctx)->stream[1],high,us);
}
// A receiver's preset ('C'), by role: the firmware's own table, or the image KAT Mobile sent.
static void load_rx_preset(Remote* r,const SubGhzDevice* dev,unsigned role) {
    static const FuriHalSubGhzPreset named[KAT_RX_PRESETS]={FuriHalSubGhzPresetOok650Async,
        FuriHalSubGhzPreset2FSKDev238Async,FuriHalSubGhzPreset2FSKDev476Async,FuriHalSubGhzPresetCustom,
        FuriHalSubGhzPresetOok270Async};
    uint8_t preset=r->rx_preset[role];
    subghz_devices_load_preset(dev,named[preset],preset==3?r->rx_image[role]:NULL);
}
static const char* rx_preset_name(const Remote* r,unsigned role) {
    static const char* const names[KAT_RX_PRESETS]={"AM650","FM238","FM476","Custom","AM270"};
    return r->rx_name[role][0]?r->rx_name[role]:names[r->rx_preset[role]];
}
// Every Bluetooth session starts with AM650 and FM238, as 0.13 did, until KAT Mobile sends 'C': at
// startup, on 'T' and wherever a session ends, so a phone that sends no 'C' never gets another
// phone's presets.
static void rx_presets_default(Remote* r) {
    r->rx_preset[0]=0;
    r->rx_preset[1]=1;
    r->rx_name[0][0]=r->rx_name[1][0]='\0';
}
// 'C': the preset a receiver starts with (kat_stream.h). Status: 1 a bad preset, 2 while receiving.
static uint8_t rx_preset_set(Remote* r,const uint8_t* p) {
    if(!kat_rx_preset_ok(p)) return 1;
    if(atomic_load(&r->receiving) || atomic_load(&r->dual) || atomic_load(&r->transmitting)) return 2;
    unsigned role=p[0];
    r->rx_preset[role]=p[1];
    if(p[1]==3) memcpy(r->rx_image[role],p+KAT_RX_IMAGE,p[2]);
    kat_rx_preset_name(p,r->rx_name[role]);
    return 0;
}
static void rx(Remote* r,bool enable) {
    if(enable==atomic_load(&r->receiving)) return;
    if(enable) {
        atomic_store(&r->heard_named,false);
        memset(r->counts,0,sizeof(r->counts));
        r->rx_start_ms=furi_get_tick();
        r->armed=true; r->quiet=0;
        r->valid_edges=0;
        atomic_store(&r->unknown_groups,0);
        r->size=0;
        kat_stream_reset(&r->stream[0],r->stream_wanted);
        subghz_devices_flush_rx(r->radio);
        subghz_devices_start_async_rx(r->radio,edge,r);
    } else {
        subghz_devices_stop_async_rx(r->radio);
        finish_preview(r,furi_get_tick());
        subghz_devices_idle(r->radio);
    }
    atomic_store(&r->receiving,enable);
}
static LevelDuration led_pulse(void* ctx) {
    Remote* r=ctx;
    unsigned i=r->tx_index++;
    if(i>=50*LED_FRAME_COUNT) return level_duration_reset();
    unsigned pos=i%50;
    return level_duration_make((pos%2)==0,r->tx_frame[pos]);
}
static bool send_led(Remote* r,const uint16_t* frame) {
    int32_t signed_frame[50];
    for(unsigned i=0;i<50;i++) signed_frame[i]=(i%2)?-(int32_t)frame[i]:frame[i];
    if(kat_fast_led_check(signed_frame,50)!=LedMatch) return false;
    for(unsigned i=0;i<24;i++) {
        bool expected=(KAT_LED_WORD>>(23-i))&1;
        if((frame[i*2]>frame[i*2+1])!=expected) return false;
    }
    // Recover the LED symbol period from edge pairs: CC1101 OOK slicing
    // stretches highs at the expense of lows. The archived RX frame stays intact.
    uint32_t period_sum=0;
    for(unsigned i=0;i<48;i++) period_sum+=frame[i];
    uint16_t unit=(period_sum+48)/96;
    for(unsigned i=0;i<24;i++) {
        bool one=(KAT_LED_WORD>>(23-i))&1;
        uint16_t high=(one?3u:1u)*unit-4u;
        r->tx_frame[2*i]=high;
        r->tx_frame[2*i+1]=4u*unit-high;
    }
    r->tx_frame[48]=unit;
    r->tx_frame[49]=3924; // Measured inter-frame low on this specific LED remote.
    if(!furi_hal_region_is_frequency_allowed(LED_TX_HZ)) return false;
    bool resume=atomic_load(&r->receiving);
    rx(r,false);
    r->tx_hz=LED_TX_HZ;
    r->tx_name="AM650";
    atomic_store(&r->transmitting,true);
    view_port_update(r->view);
    // The LED remote is on-off keyed: AM650 whatever receive preset ('C') the radio holds.
    subghz_devices_idle(r->radio);
    subghz_devices_load_preset(r->radio,FuriHalSubGhzPresetOok650Async,NULL);
    subghz_devices_set_frequency(r->radio,LED_TX_HZ);
    r->tx_index=0;
    bool ok=subghz_devices_start_async_tx(r->radio,led_pulse,r);
    if(ok) {
        uint32_t start=furi_get_tick();
        while(!subghz_devices_is_async_complete_tx(r->radio) && furi_get_tick()-start<1000)
            furi_delay_ms(5);
        ok=subghz_devices_is_async_complete_tx(r->radio);
        subghz_devices_stop_async_tx(r->radio);
    }
    subghz_devices_idle(r->radio);
    load_rx_preset(r,r->radio,0);
    atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,r->requested_hz));
    atomic_store(&r->transmitting,false);
    rx(r,resume);
    return ok;
}
/* Both receivers remain tuned continuously. Poll RSSI locally between BLE requests. */
static void dual_stop(Remote* r) {
    unsigned mode=atomic_exchange(&r->dual,0);
    if(!mode) return;
    subghz_devices_stop_async_rx(mode==1?r->radio:r->internal);
    if(r->fm_async) {
        subghz_devices_stop_async_rx(mode==1?r->internal:r->radio);
        r->fm_async=false;
    }
    subghz_devices_idle(r->internal);
    subghz_devices_sleep(r->internal);
    subghz_devices_idle(r->radio);
    subghz_devices_load_preset(r->radio,FuriHalSubGhzPresetOok650Async,NULL);
    atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,r->requested_hz));
}

static uint8_t dual_start(Remote* r,unsigned mode) {
    if(!r->external || !r->internal || !subghz_devices_is_connect(r->radio)) return 4;
    if(atomic_load(&r->receiving) || atomic_load(&r->dual)) return 2;
    if(!subghz_devices_is_frequency_valid(r->internal,r->requested_hz)) return 3;
    r->size=0;
    r->valid_edges=0;
    r->preview_enabled=false;
    atomic_store(&r->hits,0);
    kat_stream_reset(&r->stream[0],r->stream_wanted);
    kat_stream_reset(&r->stream[1],r->stream_wanted);
    subghz_devices_reset(r->internal);
    for(unsigned i=0;i<2;i++) {
        const SubGhzDevice* dev=i?r->radio:r->internal;
        bool am=(mode==1)==(i==1);
        subghz_devices_idle(dev);
        load_rx_preset(r,dev,am?0:1);
        subghz_devices_set_frequency(dev,r->requested_hz);
        subghz_devices_flush_rx(dev);
        if(am) subghz_devices_start_async_rx(dev,edge,r);
        // Streaming, the FM receiver is demodulated too (the internal radio captures on TIM2,
        // the external one on TIM17); otherwise it only measures RSSI, as before 0.13.
        else if(r->stream_wanted) {
            subghz_devices_start_async_rx(dev,edge_fm,r);
            r->fm_async=true;
        } else subghz_devices_set_rx(dev);
    }
    r->dual_peak[0]=r->dual_peak[1]=INT8_MIN;
    r->dual_samples=0;
    r->dual_origin=furi_get_tick();
    atomic_store(&r->dual,mode);
    return 0;
}

static void dual_sample(Remote* r) {
    if(!atomic_load(&r->dual)) return;
    r->dual_rssi[0]=subghz_devices_get_rssi(r->internal);
    r->dual_rssi[1]=subghz_devices_get_rssi(r->radio);
    int8_t values[2]={(int8_t)r->dual_rssi[0],(int8_t)r->dual_rssi[1]};
    for(unsigned i=0;i<2;i++) if(values[i]>r->dual_peak[i]) r->dual_peak[i]=values[i];
    if(r->dual_samples<UINT16_MAX) r->dual_samples++;
}

// Squelch each receiver's stream on its own RSSI (after dual_sample, which read both).
static void stream_service(Remote* r) {
    if(!r->stream_wanted) return;
    uint32_t now=furi_get_tick();
    unsigned mode=atomic_load(&r->dual);
    if(mode) {
        kat_stream_service(&r->stream[0],r->dual_rssi[mode==1?1:0],r->squelch,now);
        if(r->fm_async) kat_stream_service(&r->stream[1],r->dual_rssi[mode==1?0:1],r->squelch,now);
    } else if(atomic_load(&r->receiving) && !atomic_load(&r->transmitting)) {
        kat_stream_service(&r->stream[0],subghz_devices_get_rssi(r->radio),r->squelch,now);
    }
}

// 'G': up to the requested number of a receiver's queued words.
static void stream_reply(Remote* r,const Request* request) {
    const uint8_t* ask=(const uint8_t*)request->frame;
    uint8_t receiver=ask[0];
    unsigned mode=atomic_load(&r->dual);
    uint8_t reply[KAT_STREAM_REPLY_HEADER+2*KAT_STREAM_REPLY_WORDS]={'K','P','1','G',0,
        (uint8_t)(atomic_load(&r->receiving)|(r->external?2:0)|(mode?1:0))};
    bool live=r->stream_wanted && (receiver==0?(mode || atomic_load(&r->receiving)):(receiver==1 && mode && r->fm_async));
    size_t length=KAT_STREAM_REPLY_HEADER;
    if(!live) {
        reply[4]=2;
        reply[10]=receiver;
    } else {
        if(r->stream[receiver].open) reply[5]|=4;
        length=kat_stream_reply(&r->stream[receiver],reply,receiver,ask[1]);
    }
    ble_svc_serial_update_tx(r->profile->svc,reply,length);
}

// Bluetooth transmit: any transmission KAT builds (a replay, a car button, a next code), not only
// the bench LED remote ('L').
static LevelDuration tx_pulse(void* ctx) {
    Remote* r=ctx;
    bool level;
    uint32_t us;
    return kat_tx_next(&r->tx,&level,&us)?level_duration_make(level,us):level_duration_reset();
}

static void tx_release(Remote* r) {
    free(r->tx.words);
    r->tx=(KatTx){0};
}

// 'Y': one chunk of the upload; a chunk at offset 0 starts a new one.
static uint8_t tx_upload(Remote* r,const uint8_t* p) {
    if(atomic_load(&r->transmitting)) return 2;
    uint16_t total=kat_tx_total(p);
    if(kat_tx_offset(p)==0 && total && total<=KAT_TX_MAX_WORDS) {
        tx_release(r);
        r->tx.words=malloc(total*sizeof(uint16_t));
    }
    return kat_tx_chunk(&r->tx,p)?0:1;
}

// 'Z': play the upload: frequency (u32), words (u16), preset (0 AM650, 1 FM238, 2 FM476, 3 the
// register image that follows), image length. Reception pauses and resumes. Status: 1 nothing or
// not all of it uploaded, a bad preset; 3 the radio cannot tune there; 5 the region lock refuses
// it; 6 the radio did not finish.
static uint8_t tx_play(Remote* r,const uint8_t* p) {
    uint32_t hz;
    memcpy(&hz,p,sizeof(hz));
    uint16_t total=(uint16_t)(p[4]|p[5]<<8);
    uint8_t preset=p[6], length=p[7];
    if(!r->tx.words || !r->tx.total || r->tx.have!=r->tx.total || total!=r->tx.total) return 1;
    if(preset>3 || (preset==3 && !kat_tx_preset_ok(p+8,length))) return 1;
    if(atomic_load(&r->transmitting)) return 2;
    if(!subghz_devices_is_frequency_valid(r->radio,hz)) return 3;
    if(!furi_hal_region_is_frequency_allowed(hz)) return 5;
    unsigned dual=atomic_load(&r->dual);
    bool resume=atomic_load(&r->receiving);
    if(dual) dual_stop(r); else rx(r,false);
    r->tx_hz=hz;
    static const char* const tx_names[]={"AM650","FM238","FM476","Custom"};
    r->tx_name=tx_names[preset];
    atomic_store(&r->transmitting,true);
    view_port_update(r->view);
    static const FuriHalSubGhzPreset named[]={FuriHalSubGhzPresetOok650Async,
        FuriHalSubGhzPreset2FSKDev238Async,FuriHalSubGhzPreset2FSKDev476Async};
    subghz_devices_idle(r->radio);
    if(preset==3) {
        memcpy(r->tx_preset,p+8,length);
        subghz_devices_load_preset(r->radio,FuriHalSubGhzPresetCustom,r->tx_preset);
    } else subghz_devices_load_preset(r->radio,named[preset],NULL);
    subghz_devices_set_frequency(r->radio,hz);
    r->tx.next=0;
    uint32_t limit=(uint32_t)(kat_tx_air_us(&r->tx)/1000)+2000;
    bool ok=subghz_devices_start_async_tx(r->radio,tx_pulse,r);
    if(ok) {
        uint32_t start=furi_get_tick();
        while(!subghz_devices_is_async_complete_tx(r->radio) && furi_get_tick()-start<limit)
            furi_delay_ms(5);
        ok=subghz_devices_is_async_complete_tx(r->radio);
        subghz_devices_stop_async_tx(r->radio);
    }
    subghz_devices_idle(r->radio);
    load_rx_preset(r,r->radio,0);
    atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,r->requested_hz));
    atomic_store(&r->transmitting,false);
    tx_release(r);
    if(dual) dual_start(r,dual); else rx(r,resume);
    r->last_poll=furi_get_tick(); // the idle watchdog does not count the time on air
    view_port_update(r->view);
    return ok?0:6;
}

static void handle(Remote* r,const Request* request) {
    uint8_t cmd=request->cmd;
    if(cmd=='H') atomic_store(&r->ready,true);
    if(!atomic_load(&r->ready)) return;
    r->last_poll=furi_get_tick();
    if(cmd=='G') {
        stream_reply(r,request);
        return;
    }
    uint8_t status=0;
    if(cmd=='T') {
        // Stream every receiver's pulses, squelched at this RSSI; set before reception starts.
        const uint8_t* p=(const uint8_t*)request->frame;
        int8_t squelch=(int8_t)p[0];
        if(atomic_load(&r->receiving) || atomic_load(&r->dual)) status=2;
        else if(squelch<-110 || squelch>-20) status=1;
        else {
            r->squelch=squelch;
            r->stream_wanted=p[1]&1;
            // A session starts here (before its 'C'), also one that follows another within the
            // idle watchdog's 5 s.
            rx_presets_default(r);
        }
    }
    else if(cmd=='Y') status=tx_upload(r,(const uint8_t*)request->frame);
    else if(cmd=='Z') status=tx_play(r,(const uint8_t*)request->frame);
    else if(cmd=='C') status=rx_preset_set(r,(const uint8_t*)request->frame);
    else if(cmd=='D' || cmd=='E') status=dual_start(r,cmd=='D'?1:2);
    else if(cmd=='J' || cmd=='K') { if(!atomic_load(&r->dual)) status=2; }
    else if(atomic_load(&r->dual) && cmd!='H' && cmd!='S' && cmd!='X') status=2;
    else if(cmd=='V' || cmd=='A') {
        int8_t threshold=(int8_t)request->frame[0];
        if(atomic_load(&r->receiving)) status=2;
        else {
            r->preview_enabled=threshold>=-100 && threshold<=-30;
            r->led_preview=(cmd=='A');
            r->led_latched=false; r->led_delivered=false;
            r->threshold=threshold;
            r->collecting=false; r->pending=false;
        }
    } else if(cmd=='B' && r->led_delivered) { /* measured LED snapshot */ } else if(cmd=='W') { /* preview delivery below */ }
    else if(cmd=='R') {
        // The receiver's preset ('C') before each start: Dual RX and transmitting load others.
        if(!atomic_load(&r->receiving)) {
            subghz_devices_idle(r->radio);
            load_rx_preset(r,r->radio,0);
            atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,r->requested_hz));
        }
        rx(r,true);
    }
    else if(cmd=='S'||cmd=='X') {
        dual_stop(r); rx(r,false);
        if(cmd=='X') {
            r->stream_wanted=false;
            rx_presets_default(r);
            tx_release(r);
        }
    }
    else if(cmd=='F') {
        uint32_t hz;
        memcpy(&hz,request->frame,sizeof(hz));
        if(!subghz_devices_is_frequency_valid(r->radio,hz)) status=3;
        else {
            bool resume=atomic_load(&r->receiving);
            rx(r,false);
            r->requested_hz=hz;
            atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,hz));
            rx(r,resume);
        }
    }
    else if(cmd=='L') status=send_led(r,request->frame)?0:1;
    else if(cmd!='P' && cmd!='M' && cmd!='U' && cmd!='H') status=2;
    uint8_t reply[115]={'K','P','1',cmd,status,atomic_load(&r->receiving)|(r->external?2:0)};
    FURI_CRITICAL_ENTER();
    uint32_t hits=atomic_load(&r->hits);
    memcpy(reply+6,&hits,4);
    memcpy(reply+10,r->last_frame,100);
    uint32_t frame_end=atomic_load(&r->last_named_ms)-r->dual_origin;
    uint32_t sample_end=furi_get_tick()-r->dual_origin;
    FURI_CRITICAL_EXIT();
    if(cmd=='K' && !status) {
        memcpy(reply+6,&r->dual_snapshot_seq,4);
        memcpy(reply+10,r->led_readout,100);
    }
    if(cmd=='F') {
        uint32_t tuned=atomic_load(&r->rx_hz);
        memcpy(reply+10,&tuned,sizeof(tuned));
    }
    // Advertise RSSI polling; keep legacy replies exactly 110 bytes.
    if(cmd=='H') {
        reply[5] |= 0xf8;
        // Pulse streaming ('T', 'G'): no LED frame starts with 16715 us, so older Remotes never
        // carry this mark.
        memcpy(reply+10,"KATS",4);
        reply[14]=1;
        reply[15]=KAT_STREAM_REPLY_WORDS;
        reply[16]=1|2; // plays uploaded transmissions ('Y', 'Z'); takes receive presets ('C')
    }
    if(atomic_load(&r->dual)) reply[5]|=1;
    if((cmd=='D' || cmd=='E') && !status) reply[5]|=0x08; /* dual LED snapshots */
    if(cmd=='J' && !status) {
        memcpy(r->led_readout,reply+10,100);
        r->dual_snapshot_seq=hits;
        reply[9]=1; /* session-relative millisecond clock */
        memcpy(reply+16,&sample_end,4);
        memcpy(reply+20,&frame_end,4);
        memcpy(reply+12,&hits,sizeof(hits));
        reply[6]=(uint8_t)atomic_load(&r->dual);
        reply[7]=(uint8_t)r->dual_peak[0];
        reply[8]=(uint8_t)r->dual_peak[1];
        memcpy(reply+10,&r->dual_samples,2);
        r->dual_peak[0]=r->dual_peak[1]=INT8_MIN;
        r->dual_samples=0;
    }
    if(cmd=='U' && r->pending) reply[5] |= 0x20;
    if(cmd=='B' && !status) {
        memcpy(reply+10,r->led_readout,sizeof(r->led_readout));
        r->led_delivered=false;
    }
    if(cmd=='W') {
        memset(reply+6,0,104);
        if(r->pending) {
            reply[6]=r->length; reply[7]=r->pre; reply[8]=(uint8_t)r->peak;
            memcpy(reply+9,&r->preview_hz,4);
            uint32_t age=furi_get_tick()-r->trigger_ms;
            memcpy(reply+13,&age,4);
            memcpy(reply+17,r->snapshot,r->length);
            if(r->led_preview && r->led_latched) {
                memcpy(r->led_readout,r->led_snapshot,sizeof(r->led_readout));
                r->led_delivered=true;
                reply[5]|=0x10;
                int32_t end_offset=(int32_t)(r->led_end_ms-r->trigger_ms);
                memcpy(reply+82,&end_offset,4);
            }
            r->pending=false;
        }
    }
    if((cmd=='M' || cmd=='U') && atomic_load(&r->receiving)) {
        reply[110]=(uint8_t)(int8_t)subghz_devices_get_rssi(r->radio);
    }
    if(cmd=='U') {
        uint32_t count=atomic_load(&r->unknown_groups);
        memcpy(reply+111,&count,sizeof(count));
    }
    ble_svc_serial_update_tx(r->profile->svc, reply, cmd=='U' ? 115 : cmd=='M' ? 111 : 110);
    if(cmd=='X') atomic_store(&r->ready,false);
    if(cmd!='P' && cmd!='M' && cmd!='U') view_port_update(r->view);
}
static bool cloud_request(void* ctx,uint8_t* data) {
    Remote* r=ctx;
    if(r->profile && atomic_exchange(&r->input_consumed,false))
        ble_svc_serial_notify_buffer_is_empty(r->profile->svc);
    Request req;
    if(furi_message_queue_get(r->requests,&req,0)!=FuriStatusOk || req.cmd!='q') return false;
    memcpy(data,req.frame,100);
    return true;
}
static void cloud_reply(void* ctx,uint8_t code,const char* value) {
    Remote* r=ctx;
    if(r->profile && atomic_exchange(&r->input_consumed,false))
        ble_svc_serial_notify_buffer_is_empty(r->profile->svc);
    uint8_t reply[110]={'K','P','1','q',code};
    strlcpy((char*)reply+6,value,104);
    if(r->profile) ble_svc_serial_update_tx(r->profile->svc,reply,sizeof(reply));
}
static uint32_t cloud_tune(void* ctx,uint32_t hz) {
    Remote* r=ctx;
    if(!subghz_devices_is_frequency_valid(r->internal,hz)) return 0;
    rx(r,false);
    uint32_t actual=subghz_devices_set_frequency(r->internal,hz);
    rx(r,true);
    return actual;
}
static float cloud_strength(void* ctx) {
    return subghz_devices_get_rssi(((Remote*)ctx)->internal);
}
static void input(InputEvent* e,void* ctx) {
    Remote* r=ctx;
    if(e->key==InputKeyBack && atomic_load(&r->cloud.active) && (e->type==InputTypeShort || e->type==InputTypeLong)) {
        atomic_store(&r->cloud.exit_requested,true);
        return;
    }
    if(e->type==InputTypeShort) furi_message_queue_put(r->keys,&e->key,0);
}
static void draw(Canvas* c,void* ctx) {
    Remote* r=ctx;
    canvas_clear(c);
    canvas_draw_icon(c,2,1,&I_kat_10px);
    canvas_set_font(c,FontPrimary);
    canvas_draw_str(c,16,10,"KAT Pocket Remote");
    canvas_draw_line(c,1,14,126,14);
    canvas_set_font(c,FontSecondary);
    if(atomic_load(&r->about)) {
        if(atomic_load(&r->links)) {
            canvas_draw_str(c,3,25,"github.com/KaraZajac");
            canvas_draw_str(c,3,35,"  /KAT-Mobile");
            canvas_draw_str(c,3,47,"github.com/viruskrew");
            canvas_draw_str(c,3,62,"< Credits");
        } else {
            canvas_draw_icon(c,3,18,&I_cookie_small);
            canvas_draw_str(c,24,27,"[ REMOTE v0.14 ]");
            canvas_draw_str(c,24,38,"Coded by CooKie");
            canvas_draw_str(c,3,49,"Thanks to Kara Zajac");
            canvas_draw_str(c,3,62,"Back");
            canvas_draw_str_aligned(c,126,62,AlignRight,AlignBottom,"GitHub >");
        }
        return;
    }
    if(atomic_load(&r->cloud.active)) {
        canvas_draw_str(c,3,26,"REMOTE RX   /   WI-FI");
        canvas_draw_str(c,3,39,atomic_load(&r->cloud.status));
        char count[32];
        snprintf(count,sizeof(count),"Published %u  /  heard %u",atomic_load(&r->cloud.delivered),atomic_load(&r->cloud.presses));
        canvas_draw_str(c,3,50,count);
        canvas_draw_str(c,3,62,"Back: Stop");
        return;
    }
    const char* state=atomic_load(&r->error)?"Bluetooth unavailable":
        !atomic_load(&r->enabled)?"Bluetooth off":
        atomic_load(&r->transmitting)?"Transmitting":
        atomic_load(&r->dual)?(r->stream_wanted?"Dual AM + FM: KAT":"Dual AM + FM"):
        atomic_load(&r->receiving)?(r->stream_wanted?"Streaming to KAT":"Working"):
        atomic_load(&r->ready)?"Connected":"Waiting for KAT Mobile";
    canvas_set_font(c,FontPrimary);
    canvas_draw_str_aligned(c,64,32,AlignCenter,AlignBottom,state);
    canvas_set_font(c,FontSecondary);
    bool sending=atomic_load(&r->transmitting);
    uint32_t khz=((sending?r->tx_hz:atomic_load(&r->rx_hz))+500)/1000;
    char channel[32];
    snprintf(channel,sizeof(channel),"%s | %lu.%03lu MHz | %s",r->external?"EXT":"INT",(unsigned long)(khz/1000),(unsigned long)(khz%1000),
        sending?(r->tx_name?r->tx_name:"AM650"):rx_preset_name(r,0));
    // Dual RX mode 1 puts the AM receiver on the external module, mode 2 on the built-in radio.
    unsigned dual=atomic_load(&r->dual);
    if(dual) snprintf(channel,sizeof(channel),"INT %s | EXT %s",rx_preset_name(r,dual==1?1:0),rx_preset_name(r,dual==1?0:1));
    canvas_draw_str_aligned(c,64,46,AlignCenter,AlignBottom,channel);
    canvas_draw_line(c,1,51,126,51);
    canvas_draw_str(c,1,62,"< About  > Wi-Fi");
    canvas_draw_str_aligned(c,126,62,AlignRight,AlignBottom,
        !atomic_load(&r->enabled)?"OK: Enable":atomic_load(&r->ready)?"OK: End":"Back: Exit");
}
static void open_ble(Remote* r) {
    r->profile=(Profile*)bt_profile_start(r->bt,&profile_template,NULL);
    atomic_store(&r->error,r->profile==NULL);
    if(r->profile) ble_svc_serial_set_callbacks(r->profile->svc,128,incoming,r);
}
int32_t kat_pocket_remote_app(void* arg) {
    UNUSED(arg);
    Remote* r=calloc(1,sizeof(Remote));
    r->requests=furi_message_queue_alloc(4,sizeof(Request));
    r->keys=furi_message_queue_alloc(8,sizeof(InputKey));
    r->bt=furi_record_open(RECORD_BT);
    subghz_devices_init();
    r->internal=r->radio=subghz_devices_get_by_name("cc1101_int");
    Power* power=furi_record_open(RECORD_POWER);
    bool otg=power_is_otg_enabled(power);
    const SubGhzDevice* ext=subghz_devices_get_by_name("cc1101_ext");
    if(ext) {
        if(!otg) power_enable_otg(power,true);
        furi_delay_ms(20);
        if(subghz_devices_is_connect(ext) && subghz_devices_begin(ext)) {
            r->radio=ext;
            r->external=true;
        } else if(!otg) power_enable_otg(power,false);
    }
    subghz_devices_reset(r->radio);
    subghz_devices_idle(r->radio);
    subghz_devices_load_preset(r->radio,FuriHalSubGhzPresetOok650Async,NULL);
    rx_presets_default(r);
    r->requested_hz=HZ;
    atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,HZ));
    BtSettings settings;
    bt_settings_load(&settings);
    atomic_store(&r->enabled,settings.enabled);
    r->view=view_port_alloc();
    view_port_draw_callback_set(r->view,draw,r);
    view_port_input_callback_set(r->view,input,r);
    Gui* gui=furi_record_open(RECORD_GUI);
    gui_add_view_port(gui,r->view,GuiLayerFullscreen);
    if(settings.enabled) open_ble(r);
    for(;;) {
        InputKey k;
        bool live=atomic_load(&r->receiving) || atomic_load(&r->dual);
        // Streaming: sample the squelch and answer 'G' every 2 ms.
        uint32_t wait=r->stream_wanted && live?2:r->preview_enabled && atomic_load(&r->receiving)?4:15;
        if(furi_message_queue_get(r->keys,&k,wait)==FuriStatusOk) {
            if(atomic_load(&r->about)) {
                if(k==InputKeyBack) {
                    atomic_store(&r->about,false);
                    atomic_store(&r->links,false);
                } else if(k==InputKeyRight || k==InputKeyLeft)
                    atomic_store(&r->links,k==InputKeyRight);
            }
            else if(k==InputKeyBack) break;
            else if(k==InputKeyRight) {
                dual_stop(r);
                rx(r,false);
                r->stream_wanted=false;
                rx_presets_default(r);
                const SubGhzDevice* previous=r->radio;
                r->radio=r->internal;
                bool powered=power_is_otg_enabled(power);
                if(!powered) power_enable_otg(power,true);
                subghz_devices_reset(r->radio);
                subghz_devices_load_preset(r->radio,FuriHalSubGhzPresetOok650Async,NULL);
                uint32_t hz=subghz_devices_set_frequency(r->radio,HZ);
                r->cloud.keys=r->keys;
                r->cloud.owner=r;
                r->cloud.request=cloud_request;
                r->cloud.reply=cloud_reply;
                r->cloud.strength=cloud_strength;
                r->cloud.tune=cloud_tune;
                r->cloud.view=r->view;
                atomic_store(&r->cloud.status,"Starting");
                atomic_store(&r->cloud.presses,0);
                atomic_store(&r->cloud.delivered,0);
                atomic_store(&r->cloud.exit_requested,false);
                atomic_store(&r->cloud.active,true);
                rx(r,true);
                remote_rx_run(&r->cloud,hz);
                rx(r,false);
                atomic_store(&r->cloud.active,false);
                r->radio=previous;
                subghz_devices_load_preset(r->radio,FuriHalSubGhzPresetOok650Async,NULL);
                atomic_store(&r->rx_hz,subghz_devices_set_frequency(r->radio,r->requested_hz));
                if(!powered) power_enable_otg(power,false);
            }
            else if(k==InputKeyLeft) atomic_store(&r->about,true);
            else if(k==InputKeyOk && !settings.enabled) {
                settings.enabled=true;
                bt_settings_save(&settings);
                atomic_store(&r->enabled,true);
                open_ble(r);
            } else if(k==InputKeyOk && atomic_load(&r->ready)) {
                dual_stop(r); rx(r,false);
                r->stream_wanted=false;
                rx_presets_default(r);
                atomic_store(&r->ready,false);
                bt_disconnect(r->bt);
            }
            view_port_update(r->view);
        }
        if(r->profile && atomic_exchange(&r->input_consumed,false))
            ble_svc_serial_notify_buffer_is_empty(r->profile->svc);
        dual_sample(r);
        monitor_preview(r);
        stream_service(r);
        Request request;
        if(furi_message_queue_get(r->requests,&request,0)==FuriStatusOk) {
            if(request.cmd=='q' && ((uint8_t*)request.frame)[0]=='O' && !atomic_load(&r->receiving)) {
                InputKey key=InputKeyRight;
                atomic_store(&r->about,false);
                furi_message_queue_put(r->keys,&key,0);
                cloud_reply(r,0,"Opening");
            } else handle(r,&request);
        }
        if(atomic_load(&r->ready) && furi_get_tick()-r->last_poll>5000) {
            dual_stop(r); rx(r,false); atomic_store(&r->ready,false); view_port_update(r->view);
            r->stream_wanted=false;
            rx_presets_default(r);
            tx_release(r);
        }
    }
    dual_stop(r); rx(r,false);
    tx_release(r);
    if(r->profile) {
        ble_svc_serial_set_callbacks(r->profile->svc,0,NULL,NULL);
        bt_profile_restore_default(r->bt);
    }
    subghz_devices_sleep(r->radio);
    if(r->external) subghz_devices_end(r->radio);
    subghz_devices_deinit();
    if(r->external && !otg) power_enable_otg(power,false);
    furi_record_close(RECORD_POWER);
    view_port_enabled_set(r->view,false);
    gui_remove_view_port(gui,r->view);
    view_port_free(r->view);
    furi_record_close(RECORD_GUI);
    furi_record_close(RECORD_BT);
    furi_message_queue_free(r->keys);
    furi_message_queue_free(r->requests);
    free(r);
    return 0;
}

// SPDX-License-Identifier: GPL-3.0-or-later
// KAT Pocket Remote 0.13: each receiver's pulses for KAT Mobile's decoders, so every protocol KAT
// reads arrives over Bluetooth, not only 24-bit LED frames (KAT Mobile's side:
// native/src/mobile_ble.rs).
//
// The capture ISR writes every pulse into a ring. The main loop squelches on the radio's RSSI: once
// it is at or above the threshold KAT Mobile set, the main loop moves the pulses into the outgoing
// queue, starting KAT_STREAM_PREROLL pulses earlier so the preamble is kept, until the RSSI has
// stayed below for KAT_STREAM_HOLD_MS; then a break goes out, so KAT Mobile's decoders report the
// frames they hold. 'G' requests drain the queue.
//
// A word: bit 15 the level (1 HIGH); bit 14 clear: bits 0-13 the duration in us (1-16383); bit 14
// set: bits 0-13 the duration in 32 us steps (up to 524 ms, longer saturates). 0 is a break: pulses
// are missing there (the squelch closed, a buffer overran, or the firmware lost capture edges).
//
// Transmissions come the other way in the same words: KatTx below.
#pragma once
#include <stdatomic.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define KAT_STREAM_CAPTURE 2048u /* pulses the ISR ring holds, a power of two */
#define KAT_STREAM_QUEUE 4096u /* words waiting for Bluetooth, a power of two */
#define KAT_STREAM_PREROLL 512u /* pulses kept from before the RSSI rose */
#define KAT_STREAM_HOLD_MS 80u /* quiet time that closes the squelch */
#define KAT_STREAM_BREAK 0u
#define KAT_STREAM_REPLY_HEADER 12u
/* 12 + 2 * 115 = 242 bytes: one packet of the serial service (243 at most). */
#define KAT_STREAM_REPLY_WORDS 115u

typedef struct {
    uint16_t capture[KAT_STREAM_CAPTURE];
    atomic_uint head; /* pulses the ISR wrote */
    uint32_t read; /* the next captured pulse the main loop looks at */
    uint16_t queue[KAT_STREAM_QUEUE];
    uint32_t queued, sent; /* words queued, words handed out (both only count up) */
    uint32_t quiet_since; /* tick the RSSI fell below the squelch, 0 while it is above */
    bool enabled, open, dropped, last_break;
} KatStream;

static inline uint16_t kat_stream_word(bool level, uint32_t us) {
    if(!us) return KAT_STREAM_BREAK;
    uint32_t body = us <= 0x3fffu ? us : 0x4000u | (((us + 16u) / 32u) > 0x3fffu ? 0x3fffu : (us + 16u) / 32u);
    return (uint16_t)((level ? 0x8000u : 0u) | body);
}

/* Before the receiver starts (its ISR is not running). */
static inline void kat_stream_reset(KatStream* s, bool enabled) {
    atomic_store(&s->head, 0);
    s->read = 0;
    s->queued = s->sent = 0;
    s->quiet_since = 0;
    s->enabled = enabled;
    s->open = s->dropped = false;
    s->last_break = true;
}

/* The capture ISR: one pulse, or (a zero duration) the firmware's capture-loss marker. */
static inline void kat_stream_capture(KatStream* s, bool level, uint32_t us) {
    unsigned h = atomic_load_explicit(&s->head, memory_order_relaxed);
    s->capture[h & (KAT_STREAM_CAPTURE - 1u)] = kat_stream_word(level, us);
    atomic_store_explicit(&s->head, h + 1u, memory_order_release);
}

static inline uint32_t kat_stream_room(const KatStream* s) {
    return KAT_STREAM_QUEUE - (s->queued - s->sent);
}

static inline void kat_stream_put(KatStream* s, uint16_t word) {
    s->queue[s->queued++ & (KAT_STREAM_QUEUE - 1u)] = word;
    s->last_break = word == KAT_STREAM_BREAK;
}

/* One word for Bluetooth. A full queue drops words, and a break marks where they were. */
static inline void kat_stream_queue(KatStream* s, uint16_t word) {
    if(word == KAT_STREAM_BREAK && s->last_break) return;
    if(s->dropped) {
        if(kat_stream_room(s) < 2u) return;
        s->dropped = false;
        kat_stream_put(s, KAT_STREAM_BREAK);
        if(word != KAT_STREAM_BREAK) kat_stream_put(s, word);
        return;
    }
    if(!kat_stream_room(s)) {
        s->dropped = true;
        return;
    }
    kat_stream_put(s, word);
}

/* The main loop, every few ms: the receiver's RSSI in dBm, the squelch, the tick in ms. */
static inline void kat_stream_service(KatStream* s, float rssi, int threshold, uint32_t now) {
    unsigned head = atomic_load_explicit(&s->head, memory_order_acquire);
    if(!s->enabled) {
        s->read = head;
        return;
    }
    if(head - s->read > KAT_STREAM_CAPTURE) {
        /* The ISR lapped the main loop: those pulses are gone. */
        s->read = head - KAT_STREAM_CAPTURE;
        if(s->open) kat_stream_queue(s, KAT_STREAM_BREAK);
    }
    bool loud = rssi >= (float)threshold;
    if(!s->open) {
        if(head - s->read > KAT_STREAM_PREROLL) s->read = head - KAT_STREAM_PREROLL;
        if(!loud) return;
        s->open = true;
        s->quiet_since = 0;
    }
    uint32_t from = s->read;
    for(; s->read != head; s->read++)
        kat_stream_queue(s, s->capture[s->read & (KAT_STREAM_CAPTURE - 1u)]);
    if(atomic_load_explicit(&s->head, memory_order_acquire) - from > KAT_STREAM_CAPTURE)
        kat_stream_queue(s, KAT_STREAM_BREAK); /* overwritten while copied */
    if(loud) {
        s->quiet_since = 0;
    } else if(!s->quiet_since) {
        s->quiet_since = now ? now : 1u;
    } else if(now - s->quiet_since >= KAT_STREAM_HOLD_MS) {
        s->open = false;
        kat_stream_queue(s, KAT_STREAM_BREAK);
    }
}

/* A word's duration in us (0 for a break). */
static inline uint32_t kat_stream_duration(uint16_t word) {
    uint32_t value = word & 0x3fffu;
    return word & 0x4000u ? value * 32u : value;
}

/* Bluetooth transmit. KAT Mobile uploads the transmission KAT built ('Y', in order, up to
 * KAT_TX_CHUNK_WORDS words each, in the words above), then plays it ('Z': frequency, word count,
 * the preset). The caller allocates the words when a 'Y' at offset 0 starts an upload. */
#define KAT_TX_MAX_WORDS 8192u
#define KAT_TX_CHUNK_WORDS 47u /* 6 + 2 * 47 = 100 payload bytes */
#define KAT_TX_PRESET_MAX 92u /* a 'Z' payload is 100 bytes: 8 + the register image */

typedef struct {
    uint16_t* words; /* the caller's storage for `total` words */
    uint16_t total, have;
    uint32_t next; /* the next word to play */
} KatTx;

/* A 'Y' payload: offset (u16), total (u16), n, 0, then n words. */
static inline uint16_t kat_tx_offset(const uint8_t* p) {
    return (uint16_t)(p[0] | p[1] << 8);
}
static inline uint16_t kat_tx_total(const uint8_t* p) {
    return (uint16_t)(p[2] | p[3] << 8);
}

/* Store one 'Y' chunk; false when it is malformed or out of order (offset 0 starts over). */
static inline bool kat_tx_chunk(KatTx* t, const uint8_t* p) {
    uint16_t offset = kat_tx_offset(p), total = kat_tx_total(p);
    unsigned n = p[4];
    if(!t->words || !total || total > KAT_TX_MAX_WORDS || !n || n > KAT_TX_CHUNK_WORDS || offset + n > total)
        return false;
    if(offset == 0) {
        t->total = total;
        t->have = 0;
    } else if(total != t->total || offset != t->have) {
        return false;
    }
    for(unsigned i = 0; i < n; i++) t->words[offset + i] = (uint16_t)(p[6 + 2 * i] | p[7 + 2 * i] << 8);
    t->have = (uint16_t)(offset + n);
    t->next = 0;
    return true;
}

/* The next pulse to play; false at the end. Breaks are skipped. */
static inline bool kat_tx_next(KatTx* t, bool* level, uint32_t* us) {
    while(t->next < t->have) {
        uint16_t w = t->words[t->next++];
        uint32_t d = kat_stream_duration(w);
        if(d) {
            *level = (w & 0x8000u) != 0;
            *us = d;
            return true;
        }
    }
    return false;
}

static inline uint64_t kat_tx_air_us(const KatTx* t) {
    uint64_t sum = 0;
    for(uint32_t i = 0; i < t->have; i++) sum += kat_stream_duration(t->words[i]);
    return sum;
}

/* A CC1101 register image as in a .sub's Custom_preset_data: address/value pairs, 00 00, then the
 * 8-byte PA table, `length` bytes in all. The firmware's loader ends the pairs at the first address
 * 0, so a pair for register 0 (00 xx) would cut the image short there: refused. */
static inline bool kat_tx_preset_ok(const uint8_t* data, unsigned length) {
    if(length < 10 || length > KAT_TX_PRESET_MAX) return false;
    unsigned i = 0;
    while(i + 1 < length && data[i] != 0) {
        if(data[i] > 0x2Eu) return false; /* not a CC1101 configuration register */
        i += 2;
    }
    return i + 2 + 8 == length && data[i + 1] == 0;
}

/* Receive presets ('C', 0.14): the preset a receiver starts with. Payload: the role (0 the only
 * receiver, or Dual RX's AM one; 1 Dual RX's FM one), the preset (0 AM650, 1 FM238, 2 FM476, 3 the
 * register image that follows, 4 AM270: the firmware's own tables by name, as 'Z' does), the
 * image's length, the image, and at KAT_RX_NAME_AT the preset's name for the Flipper's screen
 * (ASCII, NUL-padded). Every Bluetooth session ('T', and the end of the last one) starts again with
 * AM650 (role 0) and FM238 (role 1), as 0.13 did, until a 'C'. */
#define KAT_RX_ROLES 2u
#define KAT_RX_PRESETS 5u
#define KAT_RX_IMAGE 3u /* where the image starts */
#define KAT_RX_NAME_AT 94u
#define KAT_RX_NAME_MAX 6u
#define KAT_RX_IMAGE_MAX (KAT_RX_NAME_AT - KAT_RX_IMAGE) /* 91 bytes */

static inline bool kat_rx_preset_ok(const uint8_t* p) {
    if(p[0] >= KAT_RX_ROLES || p[1] >= KAT_RX_PRESETS) return false;
    if(p[1] != 3) return true;
    return p[2] <= KAT_RX_IMAGE_MAX && kat_tx_preset_ok(p + KAT_RX_IMAGE, p[2]);
}

/* The preset's name in a 'C' payload, into `name` (KAT_RX_NAME_MAX + 1 bytes): its printable ASCII
 * up to the first other byte; empty when there is none. */
static inline void kat_rx_preset_name(const uint8_t* p, char* name) {
    unsigned n = 0;
    while(n < KAT_RX_NAME_MAX && p[KAT_RX_NAME_AT + n] >= 0x20u && p[KAT_RX_NAME_AT + n] < 0x7Fu) {
        name[n] = (char)p[KAT_RX_NAME_AT + n];
        n++;
    }
    name[n] = '\0';
}

/* A 'G' reply's position, receiver, count and words (reply[0..6] are the caller's): up to `max`
 * queued words. Returns the reply's length. */
static inline size_t kat_stream_reply(KatStream* s, uint8_t* reply, uint8_t receiver, unsigned max) {
    uint32_t n = s->queued - s->sent;
    if(max > KAT_STREAM_REPLY_WORDS) max = KAT_STREAM_REPLY_WORDS;
    if(n > max) n = max;
    for(unsigned i = 0; i < 4; i++) reply[6 + i] = (uint8_t)(s->sent >> (8 * i));
    reply[10] = receiver;
    reply[11] = (uint8_t)n;
    for(uint32_t i = 0; i < n; i++) {
        uint16_t w = s->queue[(s->sent + i) & (KAT_STREAM_QUEUE - 1u)];
        reply[KAT_STREAM_REPLY_HEADER + 2 * i] = (uint8_t)w;
        reply[KAT_STREAM_REPLY_HEADER + 2 * i + 1] = (uint8_t)(w >> 8);
    }
    s->sent += n;
    return KAT_STREAM_REPLY_HEADER + 2 * n;
}

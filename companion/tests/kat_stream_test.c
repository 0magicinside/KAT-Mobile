// SPDX-License-Identifier: GPL-3.0-or-later
// Host test for kat_stream.h (the companion's pulse stream): the words (the same values as KAT
// Mobile's native/tests/ble_stream.rs), the squelch with its pre-roll and closing break, a full
// queue, a lapped capture ring and the 'G' reply layout. Both companion folders hold the same
// kat_stream.h; run with each:
//   cc -std=c11 -Wall -Wextra -Werror -I ../doctor-006/source/kat_pocket_remote kat_stream_test.c && ./a.out
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "kat_stream.h"

static KatStream s;
static unsigned failures;

#define CHECK(cond)                                                    \
    do {                                                               \
        if(!(cond)) {                                                  \
            printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);     \
            failures++;                                                \
        }                                                              \
    } while(0)

static uint32_t pending(void) {
    return s.queued - s.sent;
}

static uint16_t queued_at(uint32_t i) {
    return s.queue[(s.sent + i) & (KAT_STREAM_QUEUE - 1u)];
}

static void capture_n(unsigned n, unsigned us) {
    for(unsigned i = 0; i < n; i++) kat_stream_capture(&s, i % 2 == 0, us);
}

static void words(void) {
    CHECK(kat_stream_word(true, 500) == 0x81F4);
    CHECK(kat_stream_word(false, 500) == 0x01F4);
    CHECK(kat_stream_word(true, 16383) == 0xBFFF);
    CHECK(kat_stream_word(false, 16384) == 0x4200);
    CHECK(kat_stream_word(false, 72000) == (0x4000 | 2250));
    CHECK(kat_stream_word(true, 59500) == (0xC000 | 1859));
    CHECK(kat_stream_word(false, 10000000) == 0x7FFF);
    CHECK(kat_stream_word(true, 0) == KAT_STREAM_BREAK);
}

/* Quiet: nothing goes out, only the last KAT_STREAM_PREROLL pulses are kept. A signal opens the
 * squelch with them; KAT_STREAM_HOLD_MS of quiet closes it with one break. */
static void squelch(void) {
    kat_stream_reset(&s, true);
    capture_n(3000, 100);
    kat_stream_service(&s, -100.0f, -65, 1000);
    CHECK(pending() == 0);
    capture_n(40, 400);
    kat_stream_service(&s, -50.0f, -65, 1002);
    CHECK(s.open);
    CHECK(pending() == KAT_STREAM_PREROLL);
    CHECK(queued_at(0) != KAT_STREAM_BREAK); /* no break before the first stretch */
    capture_n(100, 400);
    kat_stream_service(&s, -60.0f, -65, 1004);
    CHECK(pending() == KAT_STREAM_PREROLL + 100);
    capture_n(10, 400);
    kat_stream_service(&s, -90.0f, -65, 1010); /* quiet starts */
    kat_stream_service(&s, -90.0f, -65, 1050);
    CHECK(s.open);
    kat_stream_service(&s, -90.0f, -65, 1010 + KAT_STREAM_HOLD_MS);
    CHECK(!s.open);
    CHECK(pending() == KAT_STREAM_PREROLL + 110 + 1);
    CHECK(queued_at(pending() - 1) == KAT_STREAM_BREAK);
    /* Closed again: a second break is never queued for the same gap. */
    kat_stream_service(&s, -90.0f, -65, 2000);
    kat_stream_queue(&s, KAT_STREAM_BREAK);
    CHECK(pending() == KAT_STREAM_PREROLL + 111);
}

/* Bluetooth falls behind: the queue keeps its oldest words, drops the rest, and a break marks
 * where they were once there is room. */
static void full_queue(void) {
    kat_stream_reset(&s, true);
    for(unsigned i = 0; i < KAT_STREAM_QUEUE + 300; i++) kat_stream_queue(&s, kat_stream_word(true, 200 + i % 7));
    CHECK(pending() == KAT_STREAM_QUEUE);
    CHECK(s.dropped);
    uint8_t reply[KAT_STREAM_REPLY_HEADER + 2 * KAT_STREAM_REPLY_WORDS];
    kat_stream_reply(&s, reply, 0, KAT_STREAM_REPLY_WORDS);
    kat_stream_queue(&s, kat_stream_word(false, 333));
    CHECK(!s.dropped);
    CHECK(queued_at(pending() - 2) == KAT_STREAM_BREAK);
    CHECK(queued_at(pending() - 1) == kat_stream_word(false, 333));
}

/* The main loop stalled while open and the ISR lapped the ring: a break, then the newest pulses. */
static void lapped(void) {
    kat_stream_reset(&s, true);
    capture_n(10, 300);
    kat_stream_service(&s, -40.0f, -65, 10);
    uint32_t before = pending();
    capture_n(KAT_STREAM_CAPTURE + 100, 300);
    kat_stream_service(&s, -40.0f, -65, 12);
    CHECK(queued_at(before) == KAT_STREAM_BREAK);
    CHECK(pending() == before + 1 + KAT_STREAM_CAPTURE);
}

/* The reply: position (words handed out before), receiver, count, words little-endian. */
static void reply_layout(void) {
    kat_stream_reset(&s, true);
    for(unsigned i = 0; i < 300; i++) kat_stream_queue(&s, kat_stream_word(i % 2, 100 + i));
    uint8_t reply[KAT_STREAM_REPLY_HEADER + 2 * KAT_STREAM_REPLY_WORDS];
    memset(reply, 0xAA, sizeof(reply));
    size_t len = kat_stream_reply(&s, reply, 1, 200);
    CHECK(len == KAT_STREAM_REPLY_HEADER + 2 * KAT_STREAM_REPLY_WORDS);
    CHECK(reply[6] == 0 && reply[7] == 0 && reply[8] == 0 && reply[9] == 0);
    CHECK(reply[10] == 1 && reply[11] == KAT_STREAM_REPLY_WORDS);
    CHECK(reply[12] == (uint8_t)kat_stream_word(false, 100) && reply[13] == (uint8_t)(kat_stream_word(false, 100) >> 8));
    len = kat_stream_reply(&s, reply, 1, 10);
    CHECK(len == KAT_STREAM_REPLY_HEADER + 20);
    CHECK(reply[6] == KAT_STREAM_REPLY_WORDS && reply[7] == 0);
    CHECK(reply[11] == 10);
    while(pending()) kat_stream_reply(&s, reply, 1, KAT_STREAM_REPLY_WORDS);
    len = kat_stream_reply(&s, reply, 1, KAT_STREAM_REPLY_WORDS);
    CHECK(len == KAT_STREAM_REPLY_HEADER && reply[11] == 0);
    CHECK(reply[6] == (uint8_t)300 && reply[7] == (uint8_t)(300 >> 8));
}

/* A 'Y' payload: offset, total, n words. */
static void y_payload(uint8_t* p, uint16_t offset, uint16_t total, const uint16_t* words, unsigned n) {
    memset(p, 0, 100);
    p[0] = (uint8_t)offset;
    p[1] = (uint8_t)(offset >> 8);
    p[2] = (uint8_t)total;
    p[3] = (uint8_t)(total >> 8);
    p[4] = (uint8_t)n;
    for(unsigned i = 0; i < n && 7 + 2 * i < 100; i++) { /* an oversized n is still claimed */
        p[6 + 2 * i] = (uint8_t)words[i];
        p[7 + 2 * i] = (uint8_t)(words[i] >> 8);
    }
}

/* An upload arrives in order and plays back as the pulses it carries, long gaps included. */
static void transmit_upload(void) {
    static uint16_t storage[KAT_TX_MAX_WORDS];
    uint16_t words[110]; /* 100 uploaded; the rest only for the chunk past the total */
    for(unsigned i = 0; i < 110; i++) words[i] = kat_stream_word(i % 2 == 0, i == 99 ? 72000 : 300 + i);
    KatTx t = {0};
    uint8_t p[100];
    y_payload(p, 0, 100, words, KAT_TX_CHUNK_WORDS);
    CHECK(!kat_tx_chunk(&t, p)); /* no storage yet */
    t.words = storage;
    CHECK(kat_tx_chunk(&t, p));
    y_payload(p, 60, 100, words + 60, 10);
    CHECK(!kat_tx_chunk(&t, p)); /* out of order */
    y_payload(p, KAT_TX_CHUNK_WORDS, 100, words + KAT_TX_CHUNK_WORDS, KAT_TX_CHUNK_WORDS);
    CHECK(kat_tx_chunk(&t, p));
    y_payload(p, 94, 100, words + 94, 7);
    CHECK(!kat_tx_chunk(&t, p)); /* past the total */
    y_payload(p, 94, 100, words + 94, 6);
    CHECK(kat_tx_chunk(&t, p));
    CHECK(t.have == 100 && t.total == 100);
    y_payload(p, 0, KAT_TX_MAX_WORDS + 1, words, 1);
    CHECK(!kat_tx_chunk(&t, p)); /* too long */
    y_payload(p, 0, 100, words, KAT_TX_CHUNK_WORDS + 1);
    CHECK(!kat_tx_chunk(&t, p)); /* too many in one chunk */
    bool level;
    uint32_t us, n = 0;
    uint64_t sum = 0;
    while(kat_tx_next(&t, &level, &us)) {
        CHECK(level == (n % 2 == 0));
        CHECK(us == (n == 99 ? 72000 : 300 + n));
        sum += us;
        n++;
    }
    CHECK(n == 100);
    CHECK(kat_tx_air_us(&t) == sum);
    /* A new upload at offset 0 starts over. */
    y_payload(p, 0, 3, words, 3);
    CHECK(kat_tx_chunk(&t, p));
    CHECK(t.have == 3 && t.total == 3 && t.next == 0);
}

/* The register image a 'Z' may carry: pairs, 00 00, the 8-byte PA table. */
static void transmit_preset(void) {
    static const uint8_t am650[] = {
        0x02, 0x0D, 0x03, 0x07, 0x08, 0x32, 0x0B, 0x06, 0x14, 0x00, 0x13, 0x00, 0x12, 0x30, 0x11,
        0x32, 0x10, 0x17, 0x18, 0x18, 0x19, 0x18, 0x1D, 0x91, 0x1C, 0x00, 0x1B, 0x07, 0x20, 0xFB,
        0x22, 0x11, 0x21, 0xB6, 0x00, 0x00, 0x00, 0xC0, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    };
    CHECK(kat_tx_preset_ok(am650, sizeof(am650)));
    CHECK(!kat_tx_preset_ok(am650, sizeof(am650) - 1)); /* PA table cut short */
    CHECK(!kat_tx_preset_ok(am650, 20)); /* no terminator */
    uint8_t bad[sizeof(am650)];
    memcpy(bad, am650, sizeof(am650));
    bad[0] = 0x3E; /* PATABLE / a status register, not configuration */
    CHECK(!kat_tx_preset_ok(bad, sizeof(bad)));
    /* A pair for register 0 (IOCFG2): the firmware's loader would stop at its address. */
    memcpy(bad, am650, sizeof(am650));
    bad[2] = 0x00;
    CHECK(!kat_tx_preset_ok(bad, sizeof(bad)));
}

/* A 'C' payload (0.14): role, preset, image length, image, name at KAT_RX_NAME_AT. */
static void receive_preset(void) {
    /* KAT's F4 (2-FSK ±14.28 kHz, Ford / JLR), as native/src/radio/preset.rs has it. */
    static const uint8_t f4[] = {
        0x02, 0x0D, 0x0B, 0x06, 0x08, 0x32, 0x07, 0x04, 0x14, 0x00, 0x13, 0x02, 0x12, 0x04, 0x11,
        0x83, 0x10, 0x6A, 0x15, 0x31, 0x18, 0x18, 0x19, 0x16, 0x1D, 0x91, 0x1C, 0x00, 0x1B, 0x07,
        0x20, 0xFB, 0x22, 0x10, 0x21, 0x56, 0x00, 0x00, 0xC0, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00,
    };
    uint8_t p[100] = {0};
    char name[KAT_RX_NAME_MAX + 1];
    p[0] = 1; /* Dual RX's FM receiver */
    p[1] = 3;
    p[2] = sizeof(f4);
    memcpy(p + KAT_RX_IMAGE, f4, sizeof(f4));
    memcpy(p + KAT_RX_NAME_AT, "F4", 2);
    CHECK(kat_rx_preset_ok(p));
    kat_rx_preset_name(p, name);
    CHECK(strcmp(name, "F4") == 0);
    p[2] = sizeof(f4) - 1; /* PA table cut short */
    CHECK(!kat_rx_preset_ok(p));
    p[2] = KAT_RX_IMAGE_MAX + 1; /* would run into the name */
    CHECK(!kat_rx_preset_ok(p));
    p[2] = sizeof(f4);
    p[0] = 2; /* no third receiver */
    CHECK(!kat_rx_preset_ok(p));
    p[0] = 0;
    p[1] = 5; /* no such preset */
    CHECK(!kat_rx_preset_ok(p));
    /* The firmware's own tables by name need no image. */
    for(uint8_t preset = 0; preset < KAT_RX_PRESETS; preset++) {
        if(preset == 3) continue;
        memset(p, 0, sizeof(p));
        p[1] = preset;
        CHECK(kat_rx_preset_ok(p));
    }
    /* A name is printable ASCII, at most six characters. */
    memcpy(p + KAT_RX_NAME_AT, "Honda1", 6);
    kat_rx_preset_name(p, name);
    CHECK(strcmp(name, "Honda1") == 0);
    p[KAT_RX_NAME_AT + 2] = 0x07;
    kat_rx_preset_name(p, name);
    CHECK(strcmp(name, "Ho") == 0);
}

/* Streaming off (an older KAT Mobile): the ring is never read into the queue. */
static void disabled(void) {
    kat_stream_reset(&s, false);
    capture_n(5000, 300);
    kat_stream_service(&s, -30.0f, -65, 5);
    CHECK(pending() == 0);
}

int main(void) {
    words();
    squelch();
    full_queue();
    lapped();
    reply_layout();
    disabled();
    transmit_upload();
    transmit_preset();
    receive_preset();
    if(failures) {
        printf("%u failed\n", failures);
        return 1;
    }
    printf("kat_stream.h: all checks passed\n");
    return 0;
}

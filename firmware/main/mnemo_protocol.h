#pragma once

#include <stddef.h>
#include <stdint.h>
#include "esp_err.h"

#define MNEMO_PROTOCOL_VERSION 1
#define MNEMO_PACKET_AUDIO 0x01
#define MNEMO_ENVELOPE_SIZE 28
#define MNEMO_AUDIO_HEADER_SIZE 40
#define MNEMO_V1_AUDIO_PAYLOAD_MAX 176

#define MNEMO_AUDIO_FLAG_START    (1U << 0)
#define MNEMO_AUDIO_FLAG_END      (1U << 1)
#define MNEMO_AUDIO_FLAG_QUESTION (1U << 2)
#define MNEMO_AUDIO_FLAG_BOOKMARK (1U << 3)

typedef struct {
    uint64_t session_id;
    uint64_t sequence;
    uint8_t chunk_id[16];
    uint32_t fragment_index;
    uint16_t flags;
    uint16_t codec;
    uint64_t monotonic_start_us;
    uint32_t duration_ms;
    const uint8_t *payload;
    uint16_t payload_len;
} mnemo_audio_packet_t;

uint32_t mnemo_crc32(const uint8_t *data, size_t length);

esp_err_t mnemo_encode_audio_packet(
    const mnemo_audio_packet_t *packet,
    uint8_t *output,
    size_t capacity,
    size_t *written);

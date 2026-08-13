#include "mnemo_protocol.h"

#include <string.h>

static void put_u16_le(uint8_t *out, uint16_t value) {
    out[0] = (uint8_t)value;
    out[1] = (uint8_t)(value >> 8);
}

static void put_u32_le(uint8_t *out, uint32_t value) {
    for (int i = 0; i < 4; ++i) out[i] = (uint8_t)(value >> (8 * i));
}

static void put_u64_le(uint8_t *out, uint64_t value) {
    for (int i = 0; i < 8; ++i) out[i] = (uint8_t)(value >> (8 * i));
}

uint32_t mnemo_crc32(const uint8_t *data, size_t length) {
    uint32_t crc = 0xffffffffU;
    for (size_t i = 0; i < length; ++i) {
        crc ^= data[i];
        for (int bit = 0; bit < 8; ++bit) {
            crc = (crc >> 1) ^ (0xedb88320U & (0U - (crc & 1U)));
        }
    }
    return ~crc;
}

esp_err_t mnemo_encode_audio_packet(
    const mnemo_audio_packet_t *packet,
    uint8_t *output,
    size_t capacity,
    size_t *written) {
    if (!packet || !output || !written || (!packet->payload && packet->payload_len)) {
        return ESP_ERR_INVALID_ARG;
    }
    if (!packet->payload_len || packet->payload_len > MNEMO_V1_AUDIO_PAYLOAD_MAX) {
        return ESP_ERR_INVALID_SIZE;
    }
    const size_t total = MNEMO_ENVELOPE_SIZE + MNEMO_AUDIO_HEADER_SIZE + packet->payload_len;
    if (capacity < total) return ESP_ERR_NO_MEM;

    memset(output, 0, total);
    output[0] = 'M';
    output[1] = 'N';
    output[2] = MNEMO_PROTOCOL_VERSION;
    output[3] = MNEMO_PACKET_AUDIO;
    put_u16_le(output + 4, MNEMO_AUDIO_HEADER_SIZE);
    put_u16_le(output + 6, packet->payload_len);
    put_u64_le(output + 8, packet->session_id);
    put_u64_le(output + 16, packet->sequence);
    put_u32_le(output + 24, mnemo_crc32(packet->payload, packet->payload_len));

    uint8_t *header = output + MNEMO_ENVELOPE_SIZE;
    memcpy(header, packet->chunk_id, 16);
    put_u32_le(header + 16, packet->fragment_index);
    put_u16_le(header + 20, packet->flags);
    put_u16_le(header + 22, packet->codec);
    put_u64_le(header + 24, packet->monotonic_start_us);
    put_u32_le(header + 32, packet->duration_ms);
    put_u32_le(header + 36, 0);
    memcpy(output + MNEMO_ENVELOPE_SIZE + MNEMO_AUDIO_HEADER_SIZE,
           packet->payload, packet->payload_len);
    *written = total;
    return ESP_OK;
}

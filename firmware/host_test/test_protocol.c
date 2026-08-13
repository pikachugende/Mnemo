#include <assert.h>
#include <stdint.h>
#include <string.h>

#include "mnemo_protocol.h"

static uint16_t u16_le(const uint8_t *value) {
    return value[0] | ((uint16_t)value[1] << 8);
}

int main(void) {
    static const uint8_t payload[] = {1, 2, 3, 4, 5};
    mnemo_audio_packet_t packet = {
        .session_id = 0x0102030405060708ULL,
        .sequence = 42,
        .fragment_index = 0,
        .flags = MNEMO_AUDIO_FLAG_START | MNEMO_AUDIO_FLAG_END,
        .codec = 1,
        .monotonic_start_us = 123456,
        .duration_ms = 5000,
        .payload = payload,
        .payload_len = sizeof(payload),
    };
    for (int i = 0; i < 16; ++i) packet.chunk_id[i] = (uint8_t)i;
    uint8_t encoded[256];
    size_t written = 0;
    assert(mnemo_encode_audio_packet(&packet, encoded, sizeof(encoded), &written) == ESP_OK);
    assert(written == MNEMO_ENVELOPE_SIZE + MNEMO_AUDIO_HEADER_SIZE + sizeof(payload));
    assert(encoded[0] == 'M' && encoded[1] == 'N');
    assert(encoded[2] == MNEMO_PROTOCOL_VERSION && encoded[3] == MNEMO_PACKET_AUDIO);
    assert(u16_le(encoded + 4) == MNEMO_AUDIO_HEADER_SIZE);
    assert(u16_le(encoded + 6) == sizeof(payload));
    assert(memcmp(encoded + MNEMO_ENVELOPE_SIZE, packet.chunk_id, 16) == 0);
    assert(memcmp(encoded + MNEMO_ENVELOPE_SIZE + MNEMO_AUDIO_HEADER_SIZE,
                  payload, sizeof(payload)) == 0);
    assert(mnemo_crc32((const uint8_t *)"123456789", 9) == 0xcbf43926U);
    packet.payload_len = MNEMO_V1_AUDIO_PAYLOAD_MAX + 1;
    assert(mnemo_encode_audio_packet(&packet, encoded, sizeof(encoded), &written) ==
           ESP_ERR_INVALID_SIZE);
    return 0;
}

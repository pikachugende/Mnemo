#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "ogg_opus.h"

static uint32_t read_u32_le(const uint8_t *value) {
    return (uint32_t)value[0] | ((uint32_t)value[1] << 8) |
           ((uint32_t)value[2] << 16) | ((uint32_t)value[3] << 24);
}

static uint32_t crc_step(uint32_t crc, uint8_t byte) {
    crc ^= (uint32_t)byte << 24;
    for (int bit = 0; bit < 8; ++bit) {
        crc = (crc & 0x80000000U) ? (crc << 1) ^ 0x04c11db7U : crc << 1;
    }
    return crc;
}

static void validate_pages(FILE *file, size_t *count, uint8_t *last_type) {
    rewind(file);
    *count = 0;
    *last_type = 0;
    for (;;) {
        uint8_t header[282];
        size_t got = fread(header, 1, 27, file);
        if (!got) break;
        assert(got == 27);
        assert(memcmp(header, "OggS", 4) == 0);
        const size_t segments = header[26];
        assert(fread(header + 27, 1, segments, file) == segments);
        size_t body_length = 0;
        for (size_t i = 0; i < segments; ++i) body_length += header[27 + i];
        uint8_t *body = malloc(body_length ? body_length : 1);
        assert(body != NULL);
        assert(fread(body, 1, body_length, file) == body_length);
        const uint32_t expected = read_u32_le(header + 22);
        memset(header + 22, 0, 4);
        uint32_t actual = 0;
        for (size_t i = 0; i < 27 + segments; ++i) actual = crc_step(actual, header[i]);
        for (size_t i = 0; i < body_length; ++i) actual = crc_step(actual, body[i]);
        free(body);
        assert(actual == expected);
        *last_type = header[5];
        (*count)++;
    }
}

int main(void) {
    FILE *file = tmpfile();
    assert(file != NULL);
    ogg_opus_writer_t writer;
    assert(ogg_opus_open(&writer, file, 0x12345678, 16000, 3) == ESP_OK);
    for (uint8_t i = 0; i < 7; ++i) {
        uint8_t packet[40];
        memset(packet, i + 1, sizeof(packet));
        assert(ogg_opus_write_packet(&writer, packet, sizeof(packet)) == ESP_OK);
    }
    assert(ogg_opus_checkpoint(&writer) == ESP_OK);

    assert(ogg_opus_recover(file) == ESP_OK);
    size_t page_count = 0;
    uint8_t last_type = 0;
    validate_pages(file, &page_count, &last_type);
    assert(page_count >= 4);
    assert((last_type & 0x04U) != 0);

    assert(fseek(file, 0, SEEK_END) == 0);
    const long recovered_size = ftell(file);
    assert(ogg_opus_recover(file) == ESP_OK);
    assert(fseek(file, 0, SEEK_END) == 0);
    assert(ftell(file) == recovered_size);
    fclose(file);
    puts("ogg recovery test passed");
    return 0;
}

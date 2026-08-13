#include "ogg_opus.h"

#include <stdlib.h>
#include <string.h>
#include <unistd.h>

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

static uint32_t get_u32_le(const uint8_t *input) {
    return (uint32_t)input[0] | ((uint32_t)input[1] << 8) |
           ((uint32_t)input[2] << 16) | ((uint32_t)input[3] << 24);
}

static uint64_t get_u64_le(const uint8_t *input) {
    uint64_t value = 0;
    for (int i = 7; i >= 0; --i) value = (value << 8) | input[i];
    return value;
}

static uint32_t ogg_crc_step(uint32_t crc, uint8_t byte) {
    crc ^= (uint32_t)byte << 24;
    for (int bit = 0; bit < 8; ++bit) {
        crc = (crc & 0x80000000U) ? (crc << 1) ^ 0x04c11db7U : crc << 1;
    }
    return crc;
}

static uint32_t ogg_crc(const uint8_t *header, size_t header_len,
                        const uint8_t *body, size_t body_len) {
    uint32_t crc = 0;
    for (size_t i = 0; i < header_len; ++i) crc = ogg_crc_step(crc, header[i]);
    for (size_t i = 0; i < body_len; ++i) crc = ogg_crc_step(crc, body[i]);
    return crc;
}

static esp_err_t write_page(ogg_opus_writer_t *writer, uint8_t header_type,
                            uint64_t granule, const uint8_t *lacing,
                            size_t lacing_count, const uint8_t *body, size_t body_len) {
    if (!writer || !writer->file || lacing_count > 255) return ESP_ERR_INVALID_ARG;
    uint8_t header[27 + OGG_OPUS_MAX_LACING] = {0};
    memcpy(header, "OggS", 4);
    header[4] = 0;
    header[5] = header_type;
    put_u64_le(header + 6, granule);
    put_u32_le(header + 14, writer->serial);
    put_u32_le(header + 18, writer->page_sequence++);
    header[26] = (uint8_t)lacing_count;
    if (lacing_count) memcpy(header + 27, lacing, lacing_count);
    const size_t header_len = 27 + lacing_count;
    put_u32_le(header + 22, ogg_crc(header, header_len, body, body_len));
    if (fwrite(header, 1, header_len, writer->file) != header_len) return ESP_FAIL;
    if (body_len && fwrite(body, 1, body_len, writer->file) != body_len) return ESP_FAIL;
    return ESP_OK;
}

static esp_err_t write_single_packet_page(ogg_opus_writer_t *writer, uint8_t type,
                                          const uint8_t *packet, size_t length) {
    uint8_t lacing[8];
    size_t count = 0;
    size_t remaining = length;
    do {
        if (count >= sizeof(lacing)) return ESP_ERR_INVALID_SIZE;
        const size_t segment = remaining >= 255 ? 255 : remaining;
        lacing[count++] = (uint8_t)segment;
        remaining -= segment;
    } while (remaining || (length > 0 && length % 255 == 0 && lacing[count - 1] == 255));
    return write_page(writer, type, 0, lacing, count, packet, length);
}

static esp_err_t flush_audio(ogg_opus_writer_t *writer, bool eos) {
    if (!writer->packet_count && !eos) return ESP_OK;
    writer->granule_position += writer->packet_count * 960U; // Opus granules always use 48 kHz.
    esp_err_t err = write_page(writer, eos ? 0x04 : 0x00, writer->granule_position,
                               writer->lacing, writer->lacing_count,
                               writer->body, writer->body_length);
    writer->lacing_count = 0;
    writer->body_length = 0;
    writer->packet_count = 0;
    return err;
}

esp_err_t ogg_opus_open(ogg_opus_writer_t *writer, FILE *file, uint32_t serial,
                        uint32_t input_sample_rate, size_t packets_per_page) {
    if (!writer || !file || !packets_per_page) return ESP_ERR_INVALID_ARG;
    memset(writer, 0, sizeof(*writer));
    writer->file = file;
    writer->serial = serial;
    writer->packets_per_page = packets_per_page;

    uint8_t head[19] = {0};
    memcpy(head, "OpusHead", 8);
    head[8] = 1;
    head[9] = 1;
    put_u16_le(head + 10, 312);
    put_u32_le(head + 12, input_sample_rate);
    put_u16_le(head + 16, 0);
    head[18] = 0;
    esp_err_t err = write_single_packet_page(writer, 0x02, head, sizeof(head));
    if (err != ESP_OK) return err;

    static const char vendor[] = "Mnemo ESP32-S3";
    uint8_t tags[8 + 4 + sizeof(vendor) - 1 + 4] = {0};
    memcpy(tags, "OpusTags", 8);
    put_u32_le(tags + 8, sizeof(vendor) - 1);
    memcpy(tags + 12, vendor, sizeof(vendor) - 1);
    put_u32_le(tags + 12 + sizeof(vendor) - 1, 0);
    return write_single_packet_page(writer, 0x00, tags, sizeof(tags));
}

esp_err_t ogg_opus_write_packet(ogg_opus_writer_t *writer,
                                 const uint8_t *packet, size_t length) {
    if (!writer || !packet || !length) return ESP_ERR_INVALID_ARG;
    size_t segments = length / 255 + 1;
    if (writer->packet_count >= writer->packets_per_page ||
        writer->lacing_count + segments > OGG_OPUS_MAX_LACING ||
        writer->body_length + length > OGG_OPUS_MAX_PAGE_BODY) {
        esp_err_t err = flush_audio(writer, false);
        if (err != ESP_OK) return err;
    }
    size_t remaining = length;
    while (remaining >= 255) {
        writer->lacing[writer->lacing_count++] = 255;
        remaining -= 255;
    }
    writer->lacing[writer->lacing_count++] = (uint8_t)remaining;
    memcpy(writer->body + writer->body_length, packet, length);
    writer->body_length += length;
    writer->packet_count++;
    return ESP_OK;
}

esp_err_t ogg_opus_checkpoint(ogg_opus_writer_t *writer) {
    if (!writer || !writer->file) return ESP_ERR_INVALID_ARG;
    esp_err_t err = flush_audio(writer, false);
    if (err != ESP_OK) return err;
    if (fflush(writer->file) != 0 || fsync(fileno(writer->file)) != 0) return ESP_FAIL;
    return ESP_OK;
}

esp_err_t ogg_opus_finish(ogg_opus_writer_t *writer) {
    if (!writer || !writer->file) return ESP_ERR_INVALID_ARG;
    esp_err_t err = flush_audio(writer, true);
    if (err != ESP_OK) return err;
    if (fflush(writer->file) != 0) return ESP_FAIL;
    if (fsync(fileno(writer->file)) != 0) return ESP_FAIL;
    return ESP_OK;
}

esp_err_t ogg_opus_recover(FILE *file) {
    if (!file || fseek(file, 0, SEEK_SET) != 0) return ESP_ERR_INVALID_ARG;
    uint8_t header[27 + OGG_OPUS_MAX_LACING];
    uint8_t *body = malloc(255U * OGG_OPUS_MAX_LACING);
    if (!body) return ESP_ERR_NO_MEM;

    long last_good = 0;
    uint32_t serial = 0;
    uint32_t next_page = 0;
    uint64_t granule = 0;
    size_t pages = 0;
    bool last_was_eos = false;
    esp_err_t result = ESP_OK;
    for (;;) {
        const size_t prefix = fread(header, 1, 27, file);
        if (prefix == 0 && feof(file)) break;
        if (prefix != 27 || memcmp(header, "OggS", 4) != 0 || header[4] != 0) break;
        const size_t segments = header[26];
        if (fread(header + 27, 1, segments, file) != segments) break;
        size_t body_length = 0;
        for (size_t i = 0; i < segments; ++i) body_length += header[27 + i];
        if (fread(body, 1, body_length, file) != body_length) break;

        const uint32_t expected_crc = get_u32_le(header + 22);
        memset(header + 22, 0, 4);
        if (ogg_crc(header, 27 + segments, body, body_length) != expected_crc) break;
        const uint32_t page_serial = get_u32_le(header + 14);
        if (pages && page_serial != serial) break;
        serial = page_serial;
        next_page = get_u32_le(header + 18) + 1;
        granule = get_u64_le(header + 6);
        last_was_eos = (header[5] & 0x04U) != 0;
        pages++;
        last_good = ftell(file);
    }

    if (pages < 3 || granule == 0) {
        result = ESP_ERR_INVALID_SIZE;
        goto done;
    }
    if (ftruncate(fileno(file), last_good) != 0 || fseek(file, last_good, SEEK_SET) != 0) {
        result = ESP_FAIL;
        goto done;
    }
    if (!last_was_eos) {
        ogg_opus_writer_t writer = {
            .file = file,
            .serial = serial,
            .page_sequence = next_page,
            .granule_position = granule,
        };
        result = write_page(&writer, 0x04, granule, NULL, 0, NULL, 0);
    }
    if (result == ESP_OK && (fflush(file) != 0 || fsync(fileno(file)) != 0)) {
        result = ESP_FAIL;
    }

done:
    free(body);
    return result;
}

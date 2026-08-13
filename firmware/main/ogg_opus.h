#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include "esp_err.h"

#define OGG_OPUS_MAX_LACING 255
#define OGG_OPUS_MAX_PAGE_BODY 16384

typedef struct {
    FILE *file;
    uint32_t serial;
    uint32_t page_sequence;
    uint64_t granule_position;
    uint8_t lacing[OGG_OPUS_MAX_LACING];
    uint8_t body[OGG_OPUS_MAX_PAGE_BODY];
    size_t lacing_count;
    size_t body_length;
    size_t packet_count;
    size_t packets_per_page;
} ogg_opus_writer_t;

esp_err_t ogg_opus_open(
    ogg_opus_writer_t *writer,
    FILE *file,
    uint32_t serial,
    uint32_t input_sample_rate,
    size_t packets_per_page);

esp_err_t ogg_opus_write_packet(ogg_opus_writer_t *writer, const uint8_t *packet, size_t length);
esp_err_t ogg_opus_checkpoint(ogg_opus_writer_t *writer);
esp_err_t ogg_opus_finish(ogg_opus_writer_t *writer);
esp_err_t ogg_opus_recover(FILE *file);

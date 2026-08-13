#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include "esp_err.h"
#include "mnemo_config.h"
#include "ogg_opus.h"

typedef struct __attribute__((packed)) {
    uint8_t chunk_id[16];
    uint64_t session_id;
    uint64_t first_sequence;
    uint64_t last_sequence;
    uint64_t monotonic_start_us;
    uint32_t duration_ms;
    uint32_t ogg_size;
    uint32_t ogg_crc32;
    uint32_t fragment_count;
    uint16_t kind;
} journal_chunk_meta_t;

typedef struct {
    FILE *file;
    ogg_opus_writer_t ogg;
    journal_chunk_meta_t meta;
    char temporary_path[96];
    char final_path[96];
    char recovery_path[104];
    bool open;
} journal_writer_t;

esp_err_t journal_init(void);
uint64_t journal_current_session_id(void);
esp_err_t journal_begin(journal_writer_t *writer, mnemo_recording_kind_t kind);
esp_err_t journal_write_opus(journal_writer_t *writer, const uint8_t *packet, size_t length);
esp_err_t journal_checkpoint(journal_writer_t *writer, uint32_t duration_ms);
esp_err_t journal_finish(journal_writer_t *writer, uint32_t duration_ms);
esp_err_t journal_abort(journal_writer_t *writer);

esp_err_t journal_next_unacked(journal_chunk_meta_t *meta);
esp_err_t journal_read_fragment(
    const journal_chunk_meta_t *meta,
    uint32_t fragment_index,
    uint8_t *output,
    size_t capacity,
    size_t *length);
esp_err_t journal_ack(uint64_t durable_through_sequence);
uint64_t journal_durable_ack(void);
bool journal_storage_pressure(void);

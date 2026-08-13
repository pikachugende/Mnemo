#include "journal.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>

#include "driver/sdspi_host.h"
#include "driver/spi_common.h"
#include "esp_check.h"
#include "esp_log.h"
#include "esp_random.h"
#include "esp_timer.h"
#include "esp_vfs_fat.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "nvs.h"
#include "sdmmc_cmd.h"

#include "mnemo_protocol.h"

#define INDEX_MAGIC 0x31494e4dU /* MNI1 */
#define INDEX_VERSION 1
#define STORAGE_RESERVE_BYTES (128ULL * 1024ULL * 1024ULL)

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint16_t version;
    uint16_t reserved;
    journal_chunk_meta_t meta;
    uint32_t crc32;
} journal_index_t;

static const char *TAG = "mnemo_journal";
static SemaphoreHandle_t s_lock;
static nvs_handle_t s_nvs;
static uint64_t s_session_id;
static uint64_t s_next_sequence;
static uint64_t s_durable_ack;
static uint64_t s_last_persisted_ack;
static bool s_ack_valid;

static void uuid_hex(const uint8_t id[16], char output[33]) {
    static const char digits[] = "0123456789abcdef";
    for (size_t i = 0; i < 16; ++i) {
        output[i * 2] = digits[id[i] >> 4];
        output[i * 2 + 1] = digits[id[i] & 0x0f];
    }
    output[32] = '\0';
}

static void paths_for_id(const uint8_t id[16], char *ogg, size_t ogg_size,
                         char *index, size_t index_size) {
    char hex[33];
    uuid_hex(id, hex);
    if (ogg) snprintf(ogg, ogg_size, "%s/%s.ogg", MNEMO_JOURNAL_DIR, hex);
    if (index) snprintf(index, index_size, "%s/%s.idx", MNEMO_JOURNAL_DIR, hex);
}

static uint32_t file_crc32(const char *path, uint32_t *size_out) {
    FILE *file = fopen(path, "rb");
    if (!file) return 0;
    uint8_t buffer[1024];
    uint32_t crc = 0xffffffffU;
    uint32_t total = 0;
    size_t got;
    while ((got = fread(buffer, 1, sizeof(buffer), file)) > 0) {
        total += got;
        for (size_t i = 0; i < got; ++i) {
            crc ^= buffer[i];
            for (int bit = 0; bit < 8; ++bit) {
                crc = (crc >> 1) ^ (0xedb88320U & (0U - (crc & 1U)));
            }
        }
    }
    fclose(file);
    if (size_out) *size_out = total;
    return ~crc;
}

static bool valid_index(const journal_index_t *index) {
    return index->magic == INDEX_MAGIC && index->version == INDEX_VERSION &&
           index->crc32 == mnemo_crc32((const uint8_t *)index, offsetof(journal_index_t, crc32));
}

static esp_err_t read_index_path(const char *path, journal_index_t *index) {
    FILE *file = fopen(path, "rb");
    if (!file) return ESP_ERR_NOT_FOUND;
    bool ok = fread(index, 1, sizeof(*index), file) == sizeof(*index);
    fclose(file);
    return ok && valid_index(index) ? ESP_OK : ESP_ERR_INVALID_CRC;
}

static esp_err_t write_index_path(const char *path, const journal_chunk_meta_t *meta) {
    char temp_path[144];
    snprintf(temp_path, sizeof(temp_path), "%s.tmp", path);
    journal_index_t index = {
        .magic = INDEX_MAGIC,
        .version = INDEX_VERSION,
        .meta = *meta,
    };
    index.crc32 = mnemo_crc32((const uint8_t *)&index, offsetof(journal_index_t, crc32));
    FILE *file = fopen(temp_path, "wb");
    if (!file) return ESP_FAIL;
    bool ok = fwrite(&index, 1, sizeof(index), file) == sizeof(index) &&
              fflush(file) == 0 && fsync(fileno(file)) == 0;
    fclose(file);
    if (!ok) {
        unlink(temp_path);
        return ESP_FAIL;
    }
    if (rename(temp_path, path) != 0) {
        // FatFs may not replace an existing destination. Keep the fully fsynced
        // .tmp file recoverable across the short unlink/rename window.
        if ((unlink(path) != 0 && errno != ENOENT) || rename(temp_path, path) != 0) {
            return ESP_FAIL;
        }
    }
    return ESP_OK;
}

static esp_err_t write_index(const journal_chunk_meta_t *meta) {
    char index_path[96];
    paths_for_id(meta->chunk_id, NULL, 0, index_path, sizeof(index_path));
    return write_index_path(index_path, meta);
}

static esp_err_t persist_u64(const char *key, uint64_t value) {
    ESP_RETURN_ON_ERROR(nvs_set_u64(s_nvs, key, value), TAG, "nvs_set_u64");
    return nvs_commit(s_nvs);
}

static void quarantine_recovery(const char *audio_path, const char *recovery_path) {
    char quarantined[128];
    snprintf(quarantined, sizeof(quarantined), "%s.corrupt", audio_path);
    rename(audio_path, quarantined);
    snprintf(quarantined, sizeof(quarantined), "%s.corrupt", recovery_path);
    rename(recovery_path, quarantined);
}

static void recover_pending_chunks(void) {
    DIR *directory = opendir(MNEMO_JOURNAL_DIR);
    if (!directory) return;
    struct dirent *entry;
    while ((entry = readdir(directory))) {
        const size_t length = strlen(entry->d_name);
        const bool recovery_file =
            length >= 8 && strcmp(entry->d_name + length - 8, ".recover") == 0;
        const bool recovery_temp =
            length >= 12 && strcmp(entry->d_name + length - 12, ".recover.tmp") == 0;
        if (!recovery_file && !recovery_temp) continue;
        char recovery_path[128];
        snprintf(recovery_path, sizeof(recovery_path), "%s/%s", MNEMO_JOURNAL_DIR,
                 entry->d_name);
        journal_index_t recovery;
        if (read_index_path(recovery_path, &recovery) != ESP_OK) continue;

        char final_path[96];
        char index_path[96];
        paths_for_id(recovery.meta.chunk_id, final_path, sizeof(final_path),
                     index_path, sizeof(index_path));
        char temporary_path[104];
        snprintf(temporary_path, sizeof(temporary_path), "%s.tmp", final_path);

        journal_index_t existing;
        if (read_index_path(index_path, &existing) == ESP_OK) {
            unlink(temporary_path);
            unlink(recovery_path);
            continue;
        }
        const char *audio_path = access(final_path, F_OK) == 0 ? final_path : temporary_path;
        FILE *audio = fopen(audio_path, "rb+");
        if (!audio || recovery.meta.duration_ms == 0 || ogg_opus_recover(audio) != ESP_OK) {
            if (audio) fclose(audio);
            ESP_LOGE(TAG, "quarantining incomplete journal %s", audio_path);
            quarantine_recovery(audio_path, recovery_path);
            continue;
        }
        fclose(audio);
        if (strcmp(audio_path, final_path) != 0 && rename(audio_path, final_path) != 0) {
            ESP_LOGE(TAG, "cannot commit recovered journal %s", audio_path);
            continue;
        }

        recovery.meta.ogg_crc32 = file_crc32(final_path, &recovery.meta.ogg_size);
        recovery.meta.fragment_count =
            (recovery.meta.ogg_size + MNEMO_BLE_SLICE_BYTES - 1) / MNEMO_BLE_SLICE_BYTES;
        if (!recovery.meta.fragment_count) {
            quarantine_recovery(final_path, recovery_path);
            continue;
        }
        recovery.meta.first_sequence = s_next_sequence;
        recovery.meta.last_sequence = s_next_sequence + recovery.meta.fragment_count - 1;
        if (write_index(&recovery.meta) != ESP_OK) continue;
        s_next_sequence = recovery.meta.last_sequence + 1;
        persist_u64("next_seq", s_next_sequence);
        unlink(recovery_path);
        ESP_LOGW(TAG, "recovered %" PRIu32 " ms journal after unclean shutdown",
                 recovery.meta.duration_ms);
    }
    closedir(directory);
}

static void reconcile_sequence_counter(void) {
    DIR *directory = opendir(MNEMO_JOURNAL_DIR);
    if (!directory) return;
    struct dirent *entry;
    uint64_t maximum = s_next_sequence;
    while ((entry = readdir(directory))) {
        const size_t length = strlen(entry->d_name);
        if (length < 4 || strcmp(entry->d_name + length - 4, ".idx") != 0) continue;
        char path[128];
        snprintf(path, sizeof(path), "%s/%s", MNEMO_JOURNAL_DIR, entry->d_name);
        journal_index_t index;
        if (read_index_path(path, &index) == ESP_OK && index.meta.last_sequence + 1 > maximum) {
            maximum = index.meta.last_sequence + 1;
        }
    }
    closedir(directory);
    if (maximum != s_next_sequence) {
        s_next_sequence = maximum;
        persist_u64("next_seq", s_next_sequence);
    }
}

static void reclaim_committed_ack(void) {
    if (!s_ack_valid) return;
    DIR *directory = opendir(MNEMO_JOURNAL_DIR);
    if (!directory) return;
    struct dirent *entry;
    while ((entry = readdir(directory))) {
        const size_t length = strlen(entry->d_name);
        if (length < 4 || strcmp(entry->d_name + length - 4, ".idx") != 0) continue;
        char index_path[128];
        snprintf(index_path, sizeof(index_path), "%s/%s", MNEMO_JOURNAL_DIR, entry->d_name);
        journal_index_t index;
        if (read_index_path(index_path, &index) != ESP_OK ||
            index.meta.last_sequence > s_durable_ack) continue;
        char ogg_path[96];
        paths_for_id(index.meta.chunk_id, ogg_path, sizeof(ogg_path), NULL, 0);
        if (unlink(ogg_path) == 0 || errno == ENOENT) {
            if (unlink(index_path) != 0 && errno != ENOENT) {
                ESP_LOGW(TAG, "cannot reclaim index %s", index_path);
            }
        } else {
            ESP_LOGW(TAG, "cannot reclaim audio %s", ogg_path);
        }
    }
    closedir(directory);
}

esp_err_t journal_init(void) {
    s_lock = xSemaphoreCreateMutex();
    if (!s_lock) return ESP_ERR_NO_MEM;

    spi_bus_config_t bus = {
        .mosi_io_num = MNEMO_SD_MOSI_GPIO,
        .miso_io_num = MNEMO_SD_MISO_GPIO,
        .sclk_io_num = MNEMO_SD_SCLK_GPIO,
        .quadwp_io_num = -1,
        .quadhd_io_num = -1,
        .max_transfer_sz = 4096,
    };
    ESP_RETURN_ON_ERROR(spi_bus_initialize(SPI2_HOST, &bus, SPI_DMA_CH_AUTO), TAG, "spi bus");
    sdmmc_host_t host = SDSPI_HOST_DEFAULT();
    host.slot = SPI2_HOST;
    sdspi_device_config_t slot = SDSPI_DEVICE_CONFIG_DEFAULT();
    slot.host_id = SPI2_HOST;
    slot.gpio_cs = MNEMO_SD_CS_GPIO;
    esp_vfs_fat_sdmmc_mount_config_t mount = {
        .format_if_mount_failed = false,
        .max_files = 8,
        .allocation_unit_size = 16 * 1024,
    };
    sdmmc_card_t *card = NULL;
    ESP_RETURN_ON_ERROR(esp_vfs_fat_sdspi_mount(MNEMO_MOUNT_POINT, &host, &slot, &mount, &card),
                        TAG, "mount sd");
    if (mkdir(MNEMO_JOURNAL_DIR, 0700) != 0 && errno != EEXIST) return ESP_FAIL;

    ESP_RETURN_ON_ERROR(nvs_open("mnemo_jrn", NVS_READWRITE, &s_nvs), TAG, "open nvs");
    if (nvs_get_u64(s_nvs, "next_seq", &s_next_sequence) != ESP_OK) s_next_sequence = 0;
    s_ack_valid = nvs_get_u64(s_nvs, "ack", &s_durable_ack) == ESP_OK;
    if (!s_ack_valid) s_durable_ack = 0;
    s_last_persisted_ack = s_durable_ack;
    s_session_id = ((uint64_t)esp_random() << 32) | esp_random();
    recover_pending_chunks();
    reconcile_sequence_counter();
    reclaim_committed_ack();
    ESP_LOGI(TAG, "session=%" PRIu64 " next=%" PRIu64 " ack=%s%" PRIu64,
             s_session_id, s_next_sequence, s_ack_valid ? "" : "unset/", s_durable_ack);
    return ESP_OK;
}

uint64_t journal_current_session_id(void) { return s_session_id; }

esp_err_t journal_begin(journal_writer_t *writer, mnemo_recording_kind_t kind) {
    if (!writer) return ESP_ERR_INVALID_ARG;
    memset(writer, 0, sizeof(*writer));
    esp_fill_random(writer->meta.chunk_id, sizeof(writer->meta.chunk_id));
    writer->meta.session_id = s_session_id;
    writer->meta.monotonic_start_us = esp_timer_get_time();
    writer->meta.kind = kind;
    paths_for_id(writer->meta.chunk_id, writer->final_path, sizeof(writer->final_path), NULL, 0);
    snprintf(writer->temporary_path, sizeof(writer->temporary_path), "%s.tmp", writer->final_path);
    snprintf(writer->recovery_path, sizeof(writer->recovery_path), "%s.recover",
             writer->final_path);
    writer->file = fopen(writer->temporary_path, "wb+");
    if (!writer->file) return ESP_FAIL;
    esp_err_t err = ogg_opus_open(&writer->ogg, writer->file, esp_random(), MNEMO_SAMPLE_RATE,
                                  MNEMO_OGG_PACKETS_PER_PAGE);
    if (err != ESP_OK) {
        fclose(writer->file);
        unlink(writer->temporary_path);
        unlink(writer->recovery_path);
        return err;
    }
    writer->open = true;
    err = ogg_opus_checkpoint(&writer->ogg);
    if (err == ESP_OK) err = write_index_path(writer->recovery_path, &writer->meta);
    if (err != ESP_OK) {
        fclose(writer->file);
        unlink(writer->temporary_path);
        unlink(writer->recovery_path);
        memset(writer, 0, sizeof(*writer));
        return err;
    }
    return ESP_OK;
}

esp_err_t journal_write_opus(journal_writer_t *writer, const uint8_t *packet, size_t length) {
    if (!writer || !writer->open) return ESP_ERR_INVALID_STATE;
    return ogg_opus_write_packet(&writer->ogg, packet, length);
}

esp_err_t journal_checkpoint(journal_writer_t *writer, uint32_t duration_ms) {
    if (!writer || !writer->open) return ESP_ERR_INVALID_STATE;
    esp_err_t err = ogg_opus_checkpoint(&writer->ogg);
    if (err != ESP_OK) return err;
    writer->meta.duration_ms = duration_ms;
    return write_index_path(writer->recovery_path, &writer->meta);
}

esp_err_t journal_finish(journal_writer_t *writer, uint32_t duration_ms) {
    if (!writer || !writer->open) return ESP_ERR_INVALID_STATE;
    ESP_RETURN_ON_ERROR(ogg_opus_finish(&writer->ogg), TAG, "finish ogg");
    fclose(writer->file);
    writer->file = NULL;
    writer->open = false;
    if (rename(writer->temporary_path, writer->final_path) != 0) return ESP_FAIL;

    writer->meta.duration_ms = duration_ms;
    writer->meta.ogg_crc32 = file_crc32(writer->final_path, &writer->meta.ogg_size);
    writer->meta.fragment_count =
        (writer->meta.ogg_size + MNEMO_BLE_SLICE_BYTES - 1) / MNEMO_BLE_SLICE_BYTES;
    if (!writer->meta.fragment_count) return ESP_ERR_INVALID_SIZE;

    xSemaphoreTake(s_lock, portMAX_DELAY);
    writer->meta.first_sequence = s_next_sequence;
    writer->meta.last_sequence = s_next_sequence + writer->meta.fragment_count - 1;
    esp_err_t err = write_index(&writer->meta);
    if (err == ESP_OK) {
        s_next_sequence = writer->meta.last_sequence + 1;
        err = persist_u64("next_seq", s_next_sequence);
    }
    xSemaphoreGive(s_lock);
    if (err == ESP_OK) unlink(writer->recovery_path);
    return err;
}

esp_err_t journal_abort(journal_writer_t *writer) {
    if (!writer) return ESP_ERR_INVALID_ARG;
    if (writer->file) fclose(writer->file);
    if (!writer->recovery_path[0]) unlink(writer->temporary_path);
    memset(writer, 0, sizeof(*writer));
    return ESP_OK;
}

esp_err_t journal_next_unacked(journal_chunk_meta_t *meta) {
    if (!meta) return ESP_ERR_INVALID_ARG;
    xSemaphoreTake(s_lock, portMAX_DELAY);
    DIR *directory = opendir(MNEMO_JOURNAL_DIR);
    if (!directory) {
        xSemaphoreGive(s_lock);
        return ESP_FAIL;
    }
    bool found = false;
    journal_chunk_meta_t best = {0};
    struct dirent *entry;
    while ((entry = readdir(directory))) {
        size_t length = strlen(entry->d_name);
        if (length < 4 || strcmp(entry->d_name + length - 4, ".idx") != 0) continue;
        char path[128];
        snprintf(path, sizeof(path), "%s/%s", MNEMO_JOURNAL_DIR, entry->d_name);
        journal_index_t index;
        if (read_index_path(path, &index) != ESP_OK ||
            (s_ack_valid && index.meta.last_sequence <= s_durable_ack)) continue;
        if (!found || index.meta.first_sequence < best.first_sequence) {
            best = index.meta;
            found = true;
        }
    }
    closedir(directory);
    if (found) *meta = best;
    xSemaphoreGive(s_lock);
    return found ? ESP_OK : ESP_ERR_NOT_FOUND;
}

esp_err_t journal_read_fragment(const journal_chunk_meta_t *meta, uint32_t fragment_index,
                                uint8_t *output, size_t capacity, size_t *length) {
    if (!meta || !output || !length || fragment_index >= meta->fragment_count) return ESP_ERR_INVALID_ARG;
    char path[96];
    paths_for_id(meta->chunk_id, path, sizeof(path), NULL, 0);
    FILE *file = fopen(path, "rb");
    if (!file) return ESP_ERR_NOT_FOUND;
    const long offset = (long)fragment_index * MNEMO_BLE_SLICE_BYTES;
    if (fseek(file, offset, SEEK_SET) != 0) { fclose(file); return ESP_FAIL; }
    const size_t wanted = meta->ogg_size - (size_t)offset > MNEMO_BLE_SLICE_BYTES
        ? MNEMO_BLE_SLICE_BYTES : meta->ogg_size - (size_t)offset;
    if (capacity < wanted) { fclose(file); return ESP_ERR_NO_MEM; }
    const size_t got = fread(output, 1, wanted, file);
    fclose(file);
    if (got != wanted) return ESP_FAIL;
    *length = got;
    return ESP_OK;
}

esp_err_t journal_ack(uint64_t durable_through_sequence) {
    xSemaphoreTake(s_lock, portMAX_DELAY);
    if (s_next_sequence == 0 || durable_through_sequence >= s_next_sequence) {
        xSemaphoreGive(s_lock);
        return ESP_ERR_INVALID_ARG;
    }
    if (s_ack_valid && durable_through_sequence <= s_durable_ack) {
        xSemaphoreGive(s_lock);
        return ESP_OK;
    }
    s_durable_ack = durable_through_sequence;
    s_ack_valid = true;
    bool will_reclaim = false;
    DIR *directory = opendir(MNEMO_JOURNAL_DIR);
    if (directory) {
        struct dirent *entry;
        while ((entry = readdir(directory))) {
            size_t length = strlen(entry->d_name);
            if (length < 4 || strcmp(entry->d_name + length - 4, ".idx") != 0) continue;
            char index_path[128];
            snprintf(index_path, sizeof(index_path), "%s/%s", MNEMO_JOURNAL_DIR, entry->d_name);
            journal_index_t index;
            if (read_index_path(index_path, &index) != ESP_OK ||
                index.meta.last_sequence > s_durable_ack) continue;
            if (!will_reclaim) {
                if (persist_u64("ack", s_durable_ack) != ESP_OK) break;
                s_last_persisted_ack = s_durable_ack;
                will_reclaim = true;
            }
            char ogg_path[96];
            paths_for_id(index.meta.chunk_id, ogg_path, sizeof(ogg_path), NULL, 0);
            if (unlink(ogg_path) == 0 || errno == ENOENT) {
                if (unlink(index_path) != 0 && errno != ENOENT) {
                    ESP_LOGW(TAG, "cannot reclaim index %s", index_path);
                }
            } else {
                ESP_LOGW(TAG, "cannot reclaim audio %s", ogg_path);
            }
        }
        closedir(directory);
    }
    if (!will_reclaim && s_durable_ack - s_last_persisted_ack >= 64) {
        if (persist_u64("ack", s_durable_ack) == ESP_OK) s_last_persisted_ack = s_durable_ack;
    }
    xSemaphoreGive(s_lock);
    return ESP_OK;
}

uint64_t journal_durable_ack(void) {
    xSemaphoreTake(s_lock, portMAX_DELAY);
    const uint64_t value = s_ack_valid ? s_durable_ack : UINT64_MAX;
    xSemaphoreGive(s_lock);
    return value;
}

bool journal_storage_pressure(void) {
    struct statvfs stats;
    if (statvfs(MNEMO_JOURNAL_DIR, &stats) != 0) return true;
    return (uint64_t)stats.f_bavail * stats.f_frsize < STORAGE_RESERVE_BYTES;
}

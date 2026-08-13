#include "audio_pipeline.h"

#include <stdlib.h>
#include <string.h>

#include "driver/i2s_pdm.h"
#include "esp_audio_enc.h"
#include "esp_check.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_opus_enc.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

#include "controls.h"
#include "journal.h"
#include "mnemo_config.h"
#include "speaker.h"

static const char *TAG = "mnemo_audio";
static i2s_chan_handle_t s_rx;
static void *s_encoder;
static int s_pcm_frame_bytes;
static int s_opus_frame_bytes;
static uint8_t *s_pcm;
static uint8_t *s_opus;

static esp_err_t initialize_microphone(void) {
    i2s_chan_config_t channel = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    channel.dma_desc_num = 8;
    channel.dma_frame_num = 320;
    ESP_RETURN_ON_ERROR(i2s_new_channel(&channel, NULL, &s_rx), TAG, "new pdm rx");
    i2s_pdm_rx_config_t config = {
        .clk_cfg = I2S_PDM_RX_CLK_DEFAULT_CONFIG(MNEMO_SAMPLE_RATE),
        .slot_cfg = I2S_PDM_RX_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO),
        .gpio_cfg = {
            .clk = MNEMO_MIC_CLK_GPIO,
            .din = MNEMO_MIC_DATA_GPIO,
            .invert_flags = {0},
        },
    };
    ESP_RETURN_ON_ERROR(i2s_channel_init_pdm_rx_mode(s_rx, &config), TAG, "pdm config");
    return i2s_channel_enable(s_rx);
}

static esp_err_t initialize_encoder(void) {
    esp_opus_enc_config_t config = ESP_OPUS_ENC_CONFIG_DEFAULT();
    config.sample_rate = MNEMO_SAMPLE_RATE;
    config.channel = 1;
    config.bits_per_sample = 16;
    config.bitrate = MNEMO_OPUS_BITRATE;
    config.frame_duration = ESP_OPUS_ENC_FRAME_DURATION_20_MS;
    config.application_mode = ESP_OPUS_ENC_APPLICATION_VOIP;
    config.complexity = MNEMO_OPUS_COMPLEXITY;
    config.enable_fec = false;
    config.enable_dtx = false;
    config.enable_vbr = true;
    if (esp_opus_enc_open(&config, sizeof(config), &s_encoder) != ESP_AUDIO_ERR_OK) return ESP_FAIL;
    if (esp_opus_enc_get_frame_size(s_encoder, &s_pcm_frame_bytes, &s_opus_frame_bytes) != ESP_AUDIO_ERR_OK) {
        return ESP_FAIL;
    }
    s_pcm = heap_caps_malloc(s_pcm_frame_bytes, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    s_opus = heap_caps_malloc(s_opus_frame_bytes, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    return s_pcm && s_opus ? ESP_OK : ESP_ERR_NO_MEM;
}

static esp_err_t close_chunk(journal_writer_t *writer, uint32_t frames) {
    if (!writer->open) return ESP_OK;
    controls_set_recording_indicator(false);
    esp_err_t err = journal_finish(writer, frames * MNEMO_FRAME_MS);
    if (esp_opus_enc_reset(s_encoder) != ESP_AUDIO_ERR_OK && err == ESP_OK) err = ESP_FAIL;
    if (err != ESP_OK) ESP_LOGE(TAG, "chunk commit failed: %s", esp_err_to_name(err));
    return err;
}

static void audio_task(void *argument) {
    (void)argument;
    journal_writer_t writer = {0};
    mnemo_recording_kind_t active_kind = MNEMO_KIND_AMBIENT;
    uint32_t frames = 0;
    bool question_complete_for_current_hold = false;
    for (;;) {
        const mnemo_recording_kind_t requested_kind = controls_recording_kind();
        if (requested_kind != MNEMO_KIND_QUESTION) question_complete_for_current_hold = false;
        const bool externally_paused =
            !controls_privacy_enabled() || speaker_is_playing() || journal_storage_pressure();
        if (externally_paused && writer.open && active_kind == MNEMO_KIND_QUESTION) {
            question_complete_for_current_hold = true;
        }
        const bool paused = externally_paused ||
            (requested_kind == MNEMO_KIND_QUESTION && question_complete_for_current_hold);
        if (paused || (writer.open && requested_kind != active_kind)) {
            close_chunk(&writer, frames);
            memset(&writer, 0, sizeof(writer));
            frames = 0;
        }
        if (paused) {
            controls_set_recording_indicator(false);
            vTaskDelay(pdMS_TO_TICKS(50));
            continue;
        }
        if (!writer.open) {
            active_kind = requested_kind;
            if (journal_begin(&writer, active_kind) != ESP_OK) {
                vTaskDelay(pdMS_TO_TICKS(1000));
                continue;
            }
            controls_set_recording_indicator(true);
        }
        size_t bytes_read = 0;
        esp_err_t err = i2s_channel_read(s_rx, s_pcm, s_pcm_frame_bytes, &bytes_read, pdMS_TO_TICKS(100));
        if (err != ESP_OK || bytes_read != (size_t)s_pcm_frame_bytes) continue;
        esp_audio_enc_in_frame_t input = {.buffer = s_pcm, .len = bytes_read};
        esp_audio_enc_out_frame_t output = {.buffer = s_opus, .len = s_opus_frame_bytes};
        if (esp_opus_enc_process(s_encoder, &input, &output) != ESP_AUDIO_ERR_OK || !output.encoded_bytes) {
            ESP_LOGW(TAG, "opus frame failed");
            continue;
        }
        if (journal_write_opus(&writer, s_opus, output.encoded_bytes) != ESP_OK) {
            journal_abort(&writer);
            frames = 0;
            continue;
        }
        frames++;
        if (frames % MNEMO_OGG_PACKETS_PER_PAGE == 0) {
            journal_checkpoint(&writer, frames * MNEMO_FRAME_MS);
        }
        const uint32_t chunk_limit = active_kind == MNEMO_KIND_QUESTION
            ? MNEMO_QUESTION_MAX_MS : MNEMO_CHUNK_MS;
        if (frames * MNEMO_FRAME_MS >= chunk_limit) {
            close_chunk(&writer, frames);
            if (active_kind == MNEMO_KIND_QUESTION) question_complete_for_current_hold = true;
            memset(&writer, 0, sizeof(writer));
            frames = 0;
        }
    }
}

esp_err_t audio_pipeline_start(void) {
    ESP_RETURN_ON_ERROR(initialize_microphone(), TAG, "microphone init");
    ESP_RETURN_ON_ERROR(initialize_encoder(), TAG, "opus init");
    return xTaskCreatePinnedToCore(audio_task, "audio", 48 * 1024, NULL, 10, NULL, 1) == pdPASS
        ? ESP_OK : ESP_ERR_NO_MEM;
}

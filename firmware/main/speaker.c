#include "speaker.h"

#include "driver/gpio.h"
#include "driver/i2s_std.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/stream_buffer.h"
#include "freertos/task.h"
#include "mnemo_config.h"

static i2s_chan_handle_t s_tx;
static StreamBufferHandle_t s_stream;
static volatile bool s_playing;

static void speaker_task(void *argument) {
    (void)argument;
    uint8_t buffer[640];
    for (;;) {
        size_t received = xStreamBufferReceive(s_stream, buffer, sizeof(buffer), pdMS_TO_TICKS(40));
        if (!received) {
            if (s_playing) {
                gpio_set_level(MNEMO_SPEAKER_ENABLE_GPIO, 0);
                s_playing = false;
            }
            continue;
        }
        if (!s_playing) {
            s_playing = true;
            gpio_set_level(MNEMO_SPEAKER_ENABLE_GPIO, 1);
            vTaskDelay(pdMS_TO_TICKS(5));
        }
        size_t written = 0;
        i2s_channel_write(s_tx, buffer, received, &written, pdMS_TO_TICKS(100));
    }
}

esp_err_t speaker_init(void) {
    gpio_config_t enable = {
        .pin_bit_mask = 1ULL << MNEMO_SPEAKER_ENABLE_GPIO,
        .mode = GPIO_MODE_OUTPUT,
    };
    ESP_ERROR_CHECK(gpio_config(&enable));
    gpio_set_level(MNEMO_SPEAKER_ENABLE_GPIO, 0);
    i2s_chan_config_t channel = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_1, I2S_ROLE_MASTER);
    ESP_ERROR_CHECK(i2s_new_channel(&channel, &s_tx, NULL));
    i2s_std_config_t config = {
        .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(MNEMO_SAMPLE_RATE),
        .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO),
        .gpio_cfg = {
            .mclk = I2S_GPIO_UNUSED,
            .bclk = MNEMO_SPEAKER_BCLK_GPIO,
            .ws = MNEMO_SPEAKER_LRCLK_GPIO,
            .dout = MNEMO_SPEAKER_DOUT_GPIO,
            .din = I2S_GPIO_UNUSED,
            .invert_flags = {0},
        },
    };
    ESP_ERROR_CHECK(i2s_channel_init_std_mode(s_tx, &config));
    ESP_ERROR_CHECK(i2s_channel_enable(s_tx));
    s_stream = xStreamBufferCreate(32 * 1024, 320);
    if (!s_stream) return ESP_ERR_NO_MEM;
    return xTaskCreate(speaker_task, "speaker", 4096, NULL, 7, NULL) == pdPASS
        ? ESP_OK : ESP_ERR_NO_MEM;
}

esp_err_t speaker_enqueue_pcm(const uint8_t *data, size_t length) {
    if (!s_stream || !data || !length) return ESP_ERR_INVALID_ARG;
    return xStreamBufferSend(s_stream, data, length, 0) == length ? ESP_OK : ESP_ERR_NO_MEM;
}

esp_err_t speaker_play_question_prompt(void) {
    static int16_t tone[1280]; // 80 ms, approximately 889 Hz square wave.
    static bool initialized;
    if (!initialized) {
        for (size_t i = 0; i < sizeof(tone) / sizeof(tone[0]); ++i) {
            tone[i] = (i / 9) % 2 ? 2200 : -2200;
        }
        initialized = true;
    }
    return speaker_enqueue_pcm((const uint8_t *)tone, sizeof(tone));
}

bool speaker_is_playing(void) {
    return s_playing || (s_stream && xStreamBufferBytesAvailable(s_stream) > 0);
}

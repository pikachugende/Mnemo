#include "audio_pipeline.h"
#include "ble_transport.h"
#include "controls.h"
#include "esp_log.h"
#include "journal.h"
#include "nvs_flash.h"
#include "speaker.h"

void app_main(void) {
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);
    ESP_ERROR_CHECK(controls_init());
    ESP_ERROR_CHECK(journal_init());
    ESP_ERROR_CHECK(speaker_init());
    ESP_ERROR_CHECK(audio_pipeline_start());
    ESP_ERROR_CHECK(ble_transport_start());
    ESP_LOGI("mnemo", "wearable started; external recording indicator is GPIO3");
}

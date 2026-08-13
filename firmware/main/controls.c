#include "controls.h"

#include "driver/gpio.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "speaker.h"

static volatile mnemo_recording_kind_t s_kind = MNEMO_KIND_AMBIENT;
static volatile bool s_privacy_enabled;

static void controls_task(void *argument) {
    (void)argument;
    bool previous_pressed = false;
    int64_t pressed_at = 0;
    int64_t bookmark_until = 0;
    for (;;) {
        const int64_t now = esp_timer_get_time();
        const bool pressed = gpio_get_level(MNEMO_BUTTON_GPIO) == 0;
        s_privacy_enabled = gpio_get_level(MNEMO_PRIVACY_SENSE_GPIO) != 0;
        if (pressed && !previous_pressed) pressed_at = now;
        if (pressed && now - pressed_at >= 300000 && s_kind != MNEMO_KIND_QUESTION) {
            s_kind = MNEMO_KIND_QUESTION;
            speaker_play_question_prompt();
        }
        if (!pressed && previous_pressed) {
            if (now - pressed_at < 300000) {
                s_kind = MNEMO_KIND_BOOKMARK;
                bookmark_until = now + 500000;
            } else {
                s_kind = MNEMO_KIND_AMBIENT;
            }
        }
        if (!pressed && s_kind == MNEMO_KIND_BOOKMARK && now >= bookmark_until) {
            s_kind = MNEMO_KIND_AMBIENT;
        }
        previous_pressed = pressed;
        vTaskDelay(pdMS_TO_TICKS(20));
    }
}

esp_err_t controls_init(void) {
    gpio_config_t inputs = {
        .pin_bit_mask = (1ULL << MNEMO_BUTTON_GPIO) | (1ULL << MNEMO_PRIVACY_SENSE_GPIO),
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    esp_err_t err = gpio_config(&inputs);
    if (err != ESP_OK) return err;
    gpio_config_t led = {
        .pin_bit_mask = 1ULL << MNEMO_LED_GPIO,
        .mode = GPIO_MODE_OUTPUT,
        .intr_type = GPIO_INTR_DISABLE,
    };
    err = gpio_config(&led);
    if (err != ESP_OK) return err;
    gpio_set_level(MNEMO_LED_GPIO, 0);
    s_privacy_enabled = gpio_get_level(MNEMO_PRIVACY_SENSE_GPIO) != 0;
    return xTaskCreate(controls_task, "controls", 3072, NULL, 6, NULL) == pdPASS
        ? ESP_OK : ESP_ERR_NO_MEM;
}

mnemo_recording_kind_t controls_recording_kind(void) { return s_kind; }
bool controls_privacy_enabled(void) { return s_privacy_enabled; }
void controls_set_recording_indicator(bool enabled) {
    gpio_set_level(MNEMO_LED_GPIO, enabled ? 1 : 0); // External LED is active-high.
}

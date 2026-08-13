#pragma once

#include <stddef.h>
#include <stdint.h>
#include <stdbool.h>
#include "esp_err.h"

esp_err_t speaker_init(void);
esp_err_t speaker_enqueue_pcm(const uint8_t *data, size_t length);
esp_err_t speaker_play_question_prompt(void);
bool speaker_is_playing(void);

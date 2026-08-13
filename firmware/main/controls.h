#pragma once

#include <stdbool.h>
#include "esp_err.h"
#include "mnemo_config.h"

esp_err_t controls_init(void);
mnemo_recording_kind_t controls_recording_kind(void);
bool controls_privacy_enabled(void);
void controls_set_recording_indicator(bool enabled);

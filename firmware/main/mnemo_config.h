#pragma once

#include "driver/gpio.h"
#include "mnemo_protocol.h"

#define MNEMO_SAMPLE_RATE               16000
#define MNEMO_BITS_PER_SAMPLE           16
#define MNEMO_CHANNELS                  1
#define MNEMO_OPUS_BITRATE              20000
#define MNEMO_OPUS_COMPLEXITY           2
#define MNEMO_FRAME_MS                  20
#define MNEMO_CHUNK_MS                  5000
#define MNEMO_QUESTION_MAX_MS           30000
#define MNEMO_OGG_PACKETS_PER_PAGE      50
#define MNEMO_BLE_SLICE_BYTES           MNEMO_V1_AUDIO_PAYLOAD_MAX

#define MNEMO_MIC_CLK_GPIO              GPIO_NUM_42
#define MNEMO_MIC_DATA_GPIO             GPIO_NUM_41
#define MNEMO_SD_CS_GPIO                GPIO_NUM_21
#define MNEMO_SD_SCLK_GPIO              GPIO_NUM_7
#define MNEMO_SD_MISO_GPIO              GPIO_NUM_8
#define MNEMO_SD_MOSI_GPIO              GPIO_NUM_9

#define MNEMO_BUTTON_GPIO               GPIO_NUM_1
#define MNEMO_PRIVACY_SENSE_GPIO        GPIO_NUM_2
#define MNEMO_LED_GPIO                  GPIO_NUM_3

#define MNEMO_SPEAKER_BCLK_GPIO         GPIO_NUM_5
#define MNEMO_SPEAKER_LRCLK_GPIO        GPIO_NUM_6
#define MNEMO_SPEAKER_DOUT_GPIO         GPIO_NUM_43
#define MNEMO_SPEAKER_ENABLE_GPIO       GPIO_NUM_4

#define MNEMO_MOUNT_POINT               "/sdcard"
#define MNEMO_JOURNAL_DIR               "/sdcard/mnemo"

typedef enum {
    MNEMO_KIND_AMBIENT = 0,
    MNEMO_KIND_QUESTION = 1,
    MNEMO_KIND_BOOKMARK = 2,
} mnemo_recording_kind_t;

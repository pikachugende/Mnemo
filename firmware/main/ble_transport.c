#include "ble_transport.h"

#include <inttypes.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>

#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "host/ble_att.h"
#include "host/ble_gap.h"
#include "host/ble_gatt.h"
#include "host/ble_hs.h"
#include "host/ble_uuid.h"
#include "nimble/ble.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "os/os_mbuf.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "store/config/ble_store_config.h"

#include "journal.h"
#include "mnemo_config.h"
#include "mnemo_protocol.h"
#include "speaker.h"

static const char *TAG = "mnemo_ble";
static uint8_t s_own_addr_type;
static volatile uint16_t s_connection = BLE_HS_CONN_HANDLE_NONE;
static volatile bool s_audio_subscribed;
static volatile bool s_status_subscribed;
static volatile bool s_link_encrypted;
static bool s_has_sent_sequence;
static uint64_t s_max_sent_sequence;
static portMUX_TYPE s_sent_lock = portMUX_INITIALIZER_UNLOCKED;
static uint16_t s_audio_value_handle;
static uint16_t s_control_value_handle;
static uint16_t s_status_value_handle;

static void reset_sent_sequences(void) {
    portENTER_CRITICAL(&s_sent_lock);
    s_has_sent_sequence = false;
    s_max_sent_sequence = 0;
    portEXIT_CRITICAL(&s_sent_lock);
}

static void note_sent_sequence(uint64_t sequence) {
    portENTER_CRITICAL(&s_sent_lock);
    if (!s_has_sent_sequence || sequence > s_max_sent_sequence) s_max_sent_sequence = sequence;
    s_has_sent_sequence = true;
    portEXIT_CRITICAL(&s_sent_lock);
}

static bool sequence_was_sent(uint64_t sequence) {
    portENTER_CRITICAL(&s_sent_lock);
    const bool sent = s_has_sent_sequence && sequence <= s_max_sent_sequence;
    portEXIT_CRITICAL(&s_sent_lock);
    return sent;
}

static int format_status(char *status, size_t capacity) {
    char ack_json[32];
    const uint64_t ack = journal_durable_ack();
    if (ack == UINT64_MAX) {
        snprintf(ack_json, sizeof(ack_json), "null");
    } else {
        snprintf(ack_json, sizeof(ack_json), "\"%" PRIu64 "\"", ack);
    }
    return snprintf(status, capacity,
        "{\"protocol\":1,\"session\":\"%" PRIu64
        "\",\"monotonic_now_us\":\"%" PRIi64
        "\",\"durable_ack\":%s,\"storage_pressure\":%s}",
        journal_current_session_id(), esp_timer_get_time(), ack_json,
        journal_storage_pressure() ? "true" : "false");
}

static const ble_uuid128_t s_service_uuid = BLE_UUID128_INIT(
    0x79, 0x72, 0x6f, 0x6d, 0x65, 0x6d, 0x2d, 0x6f,
    0x6d, 0x65, 0x6e, 0x6d, 0x00, 0x00, 0x1e, 0x7a);
static const ble_uuid128_t s_control_uuid = BLE_UUID128_INIT(
    0x79, 0x72, 0x6f, 0x6d, 0x65, 0x6d, 0x2d, 0x6f,
    0x6d, 0x65, 0x6e, 0x6d, 0x01, 0x00, 0x1e, 0x7a);
static const ble_uuid128_t s_audio_uuid = BLE_UUID128_INIT(
    0x79, 0x72, 0x6f, 0x6d, 0x65, 0x6d, 0x2d, 0x6f,
    0x6d, 0x65, 0x6e, 0x6d, 0x02, 0x00, 0x1e, 0x7a);
static const ble_uuid128_t s_status_uuid = BLE_UUID128_INIT(
    0x79, 0x72, 0x6f, 0x6d, 0x65, 0x6d, 0x2d, 0x6f,
    0x6d, 0x65, 0x6e, 0x6d, 0x03, 0x00, 0x1e, 0x7a);
static const ble_uuid128_t s_reply_uuid = BLE_UUID128_INIT(
    0x79, 0x72, 0x6f, 0x6d, 0x65, 0x6d, 0x2d, 0x6f,
    0x6d, 0x65, 0x6e, 0x6d, 0x04, 0x00, 0x1e, 0x7a);

static bool decode_cbor_uint(const uint8_t *data, size_t length, uint64_t *value) {
    if (!length || (data[0] >> 5) != 0) return false;
    uint8_t additional = data[0] & 0x1f;
    if (additional < 24) { *value = additional; return true; }
    size_t bytes = additional == 24 ? 1 : additional == 25 ? 2 :
                   additional == 26 ? 4 : additional == 27 ? 8 : 0;
    if (!bytes || length < bytes + 1) return false;
    uint64_t result = 0;
    for (size_t i = 0; i < bytes; ++i) result = (result << 8) | data[i + 1];
    *value = result;
    return true;
}

static bool parse_ack(const uint8_t *data, size_t length, uint64_t *sequence) {
    static const char key[] = "durable_through_sequence";
    for (size_t i = 0; i + sizeof(key) - 1 < length; ++i) {
        if (memcmp(data + i, key, sizeof(key) - 1) != 0) continue;
        const size_t value_offset = i + sizeof(key) - 1;
        return decode_cbor_uint(data + value_offset, length - value_offset, sequence);
    }
    return false;
}

static int gatt_access(uint16_t connection, uint16_t attribute,
                       struct ble_gatt_access_ctxt *context, void *argument) {
    (void)connection;
    const uintptr_t kind = (uintptr_t)argument;
    if (kind == 1 && context->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        const uint16_t length = OS_MBUF_PKTLEN(context->om);
        if (length > 512) return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        uint8_t data[512];
        uint16_t copied = 0;
        if (ble_hs_mbuf_to_flat(context->om, data, sizeof(data), &copied) != 0) {
            return BLE_ATT_ERR_UNLIKELY;
        }
        uint64_t ack;
        if (!parse_ack(data, copied, &ack) || !sequence_was_sent(ack)) {
            return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        }
        if (journal_ack(ack) != ESP_OK) return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        ESP_LOGD(TAG, "durable ack=%" PRIu64, ack);
        return 0;
    }
    if (kind == 2 && context->op == BLE_GATT_ACCESS_OP_READ_CHR) {
        char status[224];
        const int count = format_status(status, sizeof(status));
        if (count < 0 || count >= (int)sizeof(status)) return BLE_ATT_ERR_INSUFFICIENT_RES;
        return os_mbuf_append(context->om, status, count) == 0 ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
    }
    if (kind == 3 && context->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        const uint16_t length = OS_MBUF_PKTLEN(context->om);
        if (!length || length > 512) return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        uint8_t data[512];
        uint16_t copied = 0;
        if (ble_hs_mbuf_to_flat(context->om, data, sizeof(data), &copied) != 0) {
            return BLE_ATT_ERR_UNLIKELY;
        }
        return speaker_enqueue_pcm(data, copied) == ESP_OK ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
    }
    return BLE_ATT_ERR_UNLIKELY;
}

static const struct ble_gatt_svc_def s_services[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &s_service_uuid.u,
        .characteristics = (struct ble_gatt_chr_def[]) {
            {
                .uuid = &s_control_uuid.u,
                .access_cb = gatt_access,
                .arg = (void *)1,
                .val_handle = &s_control_value_handle,
                .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC |
                         BLE_GATT_CHR_F_INDICATE,
            },
            {
                .uuid = &s_audio_uuid.u,
                .val_handle = &s_audio_value_handle,
                .flags = BLE_GATT_CHR_F_NOTIFY,
            },
            {
                .uuid = &s_status_uuid.u,
                .access_cb = gatt_access,
                .arg = (void *)2,
                .val_handle = &s_status_value_handle,
                .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_READ_ENC |
                         BLE_GATT_CHR_F_NOTIFY,
            },
            {
                .uuid = &s_reply_uuid.u,
                .access_cb = gatt_access,
                .arg = (void *)3,
                .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP |
                         BLE_GATT_CHR_F_WRITE_ENC,
            },
            {0},
        },
    },
    {0},
};

static void advertise(void);

static int gap_event(struct ble_gap_event *event, void *argument) {
    (void)argument;
    switch (event->type) {
        case BLE_GAP_EVENT_CONNECT:
            if (event->connect.status == 0) {
                s_connection = event->connect.conn_handle;
                s_audio_subscribed = false;
                s_status_subscribed = false;
                s_link_encrypted = false;
                reset_sent_sequences();
                ble_gap_security_initiate(s_connection);
                ESP_LOGI(TAG, "connected");
            } else {
                advertise();
            }
            return 0;
        case BLE_GAP_EVENT_DISCONNECT:
            s_connection = BLE_HS_CONN_HANDLE_NONE;
            s_audio_subscribed = false;
            s_status_subscribed = false;
            s_link_encrypted = false;
            reset_sent_sequences();
            ESP_LOGI(TAG, "disconnected reason=%d", event->disconnect.reason);
            advertise();
            return 0;
        case BLE_GAP_EVENT_SUBSCRIBE:
            if (event->subscribe.attr_handle == s_audio_value_handle) {
                s_audio_subscribed = event->subscribe.cur_notify;
            } else if (event->subscribe.attr_handle == s_status_value_handle) {
                s_status_subscribed = event->subscribe.cur_notify;
            }
            return 0;
        case BLE_GAP_EVENT_MTU:
            ESP_LOGI(TAG, "mtu=%d", event->mtu.value);
            return 0;
        case BLE_GAP_EVENT_ENC_CHANGE:
            ESP_LOGI(TAG, "security status=%d", event->enc_change.status);
            s_link_encrypted = event->enc_change.status == 0;
            if (!s_link_encrypted) {
                ble_gap_terminate(event->enc_change.conn_handle, BLE_ERR_REM_USER_CONN_TERM);
            }
            return 0;
        default:
            return 0;
    }
}

static void advertise(void) {
    struct ble_hs_adv_fields fields = {0};
    fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    fields.tx_pwr_lvl_is_present = 1;
    fields.tx_pwr_lvl = BLE_HS_ADV_TX_PWR_LVL_AUTO;
    const char *name = ble_svc_gap_device_name();
    fields.name = (const uint8_t *)name;
    fields.name_len = strlen(name);
    fields.name_is_complete = 1;
    fields.uuids128 = (ble_uuid128_t *)&s_service_uuid;
    fields.num_uuids128 = 1;
    fields.uuids128_is_complete = 1;
    if (ble_gap_adv_set_fields(&fields) != 0) return;
    struct ble_gap_adv_params parameters = {0};
    parameters.conn_mode = BLE_GAP_CONN_MODE_UND;
    parameters.disc_mode = BLE_GAP_DISC_MODE_GEN;
    int rc = ble_gap_adv_start(s_own_addr_type, NULL, BLE_HS_FOREVER, &parameters, gap_event, NULL);
    if (rc != 0) ESP_LOGE(TAG, "advertise failed rc=%d", rc);
}

static void host_sync(void) {
    if (ble_hs_id_infer_auto(0, &s_own_addr_type) != 0) return;
    advertise();
}

static void host_reset(int reason) { ESP_LOGE(TAG, "host reset reason=%d", reason); }

static void host_task(void *argument) {
    (void)argument;
    nimble_port_run();
    nimble_port_freertos_deinit();
}

static uint16_t flags_for(const journal_chunk_meta_t *meta, uint32_t fragment) {
    uint16_t flags = 0;
    if (fragment == 0) flags |= MNEMO_AUDIO_FLAG_START;
    if (fragment + 1 == meta->fragment_count) flags |= MNEMO_AUDIO_FLAG_END;
    if (meta->kind == MNEMO_KIND_QUESTION) flags |= MNEMO_AUDIO_FLAG_QUESTION;
    if (meta->kind == MNEMO_KIND_BOOKMARK) flags |= MNEMO_AUDIO_FLAG_BOOKMARK;
    return flags;
}

static void sender_task(void *argument) {
    (void)argument;
    uint8_t fragment_data[MNEMO_BLE_SLICE_BYTES];
    uint8_t encoded[MNEMO_ENVELOPE_SIZE + MNEMO_AUDIO_HEADER_SIZE + MNEMO_BLE_SLICE_BYTES];
    int64_t last_status_notification_us = 0;
    for (;;) {
        const int64_t now_us = esp_timer_get_time();
        if (s_connection != BLE_HS_CONN_HANDLE_NONE && s_link_encrypted &&
            s_status_subscribed && now_us - last_status_notification_us >= 5000000) {
            char status[224];
            const int count = format_status(status, sizeof(status));
            if (count > 0 && count < (int)sizeof(status)) {
                struct os_mbuf *status_buffer = ble_hs_mbuf_from_flat(status, count);
                if (status_buffer &&
                    ble_gatts_notify_custom(
                        s_connection, s_status_value_handle, status_buffer) == 0) {
                    last_status_notification_us = now_us;
                }
            }
        }
        if (s_connection == BLE_HS_CONN_HANDLE_NONE || !s_audio_subscribed ||
            !s_link_encrypted ||
            ble_att_mtu(s_connection) < sizeof(encoded) + 3) {
            vTaskDelay(pdMS_TO_TICKS(100));
            continue;
        }
        journal_chunk_meta_t meta;
        if (journal_next_unacked(&meta) != ESP_OK) {
            vTaskDelay(pdMS_TO_TICKS(250));
            continue;
        }
        uint64_t ack = journal_durable_ack();
        uint32_t fragment = 0;
        if (ack != UINT64_MAX && ack >= meta.first_sequence) {
            fragment = (uint32_t)(ack - meta.first_sequence + 1);
        }
        while (fragment < meta.fragment_count && s_audio_subscribed) {
            size_t payload_length = 0;
            if (journal_read_fragment(&meta, fragment, fragment_data, sizeof(fragment_data),
                                      &payload_length) != ESP_OK) break;
            mnemo_audio_packet_t packet = {
                .session_id = meta.session_id,
                .sequence = meta.first_sequence + fragment,
                .fragment_index = fragment,
                .flags = flags_for(&meta, fragment),
                .codec = 1,
                .monotonic_start_us = meta.monotonic_start_us,
                .duration_ms = fragment + 1 == meta.fragment_count ? meta.duration_ms : 0,
                .payload = fragment_data,
                .payload_len = payload_length,
            };
            memcpy(packet.chunk_id, meta.chunk_id, 16);
            size_t encoded_length = 0;
            if (mnemo_encode_audio_packet(&packet, encoded, sizeof(encoded), &encoded_length) != ESP_OK) break;
            struct os_mbuf *buffer = ble_hs_mbuf_from_flat(encoded, encoded_length);
            if (!buffer) { vTaskDelay(pdMS_TO_TICKS(20)); continue; }
            int rc = ble_gatts_notify_custom(s_connection, s_audio_value_handle, buffer);
            if (rc == 0) {
                note_sent_sequence(packet.sequence);
                fragment++;
                vTaskDelay(pdMS_TO_TICKS(8));
            } else {
                vTaskDelay(pdMS_TO_TICKS(rc == BLE_HS_ENOMEM ? 20 : 100));
            }
        }
        vTaskDelay(pdMS_TO_TICKS(250));
    }
}

esp_err_t ble_transport_start(void) {
    int rc = nimble_port_init();
    if (rc != 0) return ESP_FAIL;
    ble_svc_gap_init();
    ble_svc_gatt_init();
    ble_svc_gap_device_name_set("Mnemo");
    ble_hs_cfg.reset_cb = host_reset;
    ble_hs_cfg.sync_cb = host_sync;
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_mitm = 0;
    ble_hs_cfg.sm_io_cap = BLE_HS_IO_NO_INPUT_OUTPUT;
    ble_store_config_init();
    rc = ble_gatts_count_cfg(s_services);
    if (rc == 0) rc = ble_gatts_add_svcs(s_services);
    if (rc != 0) return ESP_FAIL;
    nimble_port_freertos_init(host_task);
    return xTaskCreatePinnedToCore(sender_task, "ble_sender", 6144, NULL, 8, NULL, 0) == pdPASS
        ? ESP_OK : ESP_ERR_NO_MEM;
}

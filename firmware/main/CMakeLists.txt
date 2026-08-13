idf_component_register(
    SRCS
        "app_main.c"
        "audio_pipeline.c"
        "ble_transport.c"
        "controls.c"
        "journal.c"
        "mnemo_protocol.c"
        "ogg_opus.c"
        "speaker.c"
    INCLUDE_DIRS "."
    REQUIRES bt driver esp_timer fatfs nvs_flash sdmmc esp_audio_codec
)

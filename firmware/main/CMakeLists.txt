idf_component_register(
    SRCS "main.c" "jarvis_ble.c" "jarvis_proto.c"
    INCLUDE_DIRS "."
    REQUIRES bt nvs_flash driver esp_timer)

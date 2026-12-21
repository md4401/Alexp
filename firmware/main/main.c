// Jarvis — botão BOOT (GPIO0) via BLE GATT. Sem Wi-Fi, sem PC: liga no carregador e anuncia.
#include "driver/gpio.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "nvs_flash.h"

#include "jarvis_ble.h"
#include "jarvis_proto.h"

#define BOOT_GPIO GPIO_NUM_0        // botão BOOT do ESP32-S3-DevKitC (ativo em nível baixo)
#define POLL_MS 5
#define DEBOUNCE_MS 30
#define HEARTBEAT_MS 2000

static const char *TAG = "jarvis";

static uint32_t now_ms(void) { return (uint32_t)(esp_timer_get_time() / 1000); }

static void button_task(void *arg) {
    jv_debounce_t db;
    jv_debounce_init(&db, DEBOUNCE_MS);
    uint32_t last_hb = now_ms();
    for (;;) {
        bool pressed = gpio_get_level(BOOT_GPIO) == 0;
        uint32_t t = now_ms();
        int ev = jv_debounce_update(&db, pressed, t);
        if (ev) {
            jarvis_ble_send_event((jv_event_t)ev);
            last_hb = t;
        } else if (t - last_hb >= HEARTBEAT_MS) {
            // Reenvia o estado: o app recupera um PRESS/RELEASE perdido e detecta link morto.
            jarvis_ble_send_event(db.stable ? JV_EVT_HB_DOWN : JV_EVT_HB_UP);
            last_hb = t;
        }
        // nunca 0 ticks: com tick lento, vTaskDelay(0) não bloqueia e trava o watchdog da IDLE0
        TickType_t d = pdMS_TO_TICKS(POLL_MS);
        vTaskDelay(d > 0 ? d : 1);
    }
}

void app_main(void) {
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);

    gpio_config_t io = {
        .pin_bit_mask = 1ULL << BOOT_GPIO,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
    };
    ESP_ERROR_CHECK(gpio_config(&io));

    jarvis_ble_start();
    xTaskCreate(button_task, "button", 3072, NULL, 5, NULL);
    ESP_LOGI(TAG, "Jarvis pronto: segure BOOT para falar (via BLE).");
}

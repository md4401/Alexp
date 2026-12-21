#include "jarvis_ble.h"

#include <string.h>
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"

static const char *TAG = "jarvis_ble";

// Serviço   7f0a0001-3c1e-4b6f-9d52-6a1f5a0c0b01
// Botão     7f0a0002-3c1e-4b6f-9d52-6a1f5a0c0b01  (READ | NOTIFY)
static const ble_uuid128_t SVC_UUID = BLE_UUID128_INIT(
    0x01, 0x0b, 0x0c, 0x5a, 0x1f, 0x6a, 0x52, 0x9d, 0x6f, 0x4b, 0x1e, 0x3c, 0x01, 0x00, 0x0a, 0x7f);
static const ble_uuid128_t BTN_UUID = BLE_UUID128_INIT(
    0x01, 0x0b, 0x0c, 0x5a, 0x1f, 0x6a, 0x52, 0x9d, 0x6f, 0x4b, 0x1e, 0x3c, 0x02, 0x00, 0x0a, 0x7f);

static uint8_t s_own_addr_type;
static uint16_t s_conn = BLE_HS_CONN_HANDLE_NONE;
static uint16_t s_btn_handle;
static bool s_subscribed;
static uint8_t s_seq;
static uint8_t s_last[JV_PACKET_LEN];
static SemaphoreHandle_t s_lock;

static void advertise(void);

static int btn_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg) {
    if (ctxt->op == BLE_GATT_ACCESS_OP_READ_CHR) {
        xSemaphoreTake(s_lock, portMAX_DELAY);
        int rc = os_mbuf_append(ctxt->om, s_last, sizeof(s_last));
        xSemaphoreGive(s_lock);
        return rc == 0 ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
    }
    return BLE_ATT_ERR_UNLIKELY;
}

static const struct ble_gatt_svc_def GATT_SVCS[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &SVC_UUID.u,
        .characteristics = (struct ble_gatt_chr_def[]){
            {
                .uuid = &BTN_UUID.u,
                .access_cb = btn_access,
                .val_handle = &s_btn_handle,
                .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_NOTIFY,
            },
            {0},
        },
    },
    {0},
};

static void notify_locked(const uint8_t *pkt) {
    if (s_conn == BLE_HS_CONN_HANDLE_NONE || !s_subscribed) return;
    struct os_mbuf *om = ble_hs_mbuf_from_flat(pkt, JV_PACKET_LEN);
    if (!om) return;
    int rc = ble_gatts_notify_custom(s_conn, s_btn_handle, om);
    if (rc != 0) ESP_LOGW(TAG, "notify falhou rc=%d", rc);
}

void jarvis_ble_send_event(jv_event_t ev) {
    uint8_t pkt[JV_PACKET_LEN];
    xSemaphoreTake(s_lock, portMAX_DELAY);
    jv_encode(pkt, ev, s_seq++, (uint32_t)(esp_timer_get_time() / 1000));
    // O valor lido sempre reflete o último ESTADO (heartbeat equivalente), não só eventos.
    memcpy(s_last, pkt, sizeof(pkt));
    if (ev == JV_EVT_PRESS) s_last[0] = JV_EVT_HB_DOWN;
    else if (ev == JV_EVT_RELEASE) s_last[0] = JV_EVT_HB_UP;
    notify_locked(pkt);
    xSemaphoreGive(s_lock);
    ESP_LOGI(TAG, "evento %d seq=%u (%s)", (int)ev, (unsigned)pkt[1], s_subscribed ? "enviado" : "sem app inscrito");
}

bool jarvis_ble_connected(void) { return s_conn != BLE_HS_CONN_HANDLE_NONE; }

static int gap_event(struct ble_gap_event *e, void *arg) {
    switch (e->type) {
    case BLE_GAP_EVENT_CONNECT:
        ESP_LOGI(TAG, "conexão %s status=%d", e->connect.status == 0 ? "ok" : "falhou", e->connect.status);
        if (e->connect.status == 0) {
            s_conn = e->connect.conn_handle;
        } else {
            advertise();
        }
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        ESP_LOGI(TAG, "desconectado (motivo=%d); voltando a anunciar", e->disconnect.reason);
        s_conn = BLE_HS_CONN_HANDLE_NONE;
        s_subscribed = false;
        advertise();
        break;
    case BLE_GAP_EVENT_SUBSCRIBE:
        if (e->subscribe.attr_handle == s_btn_handle) {
            s_subscribed = e->subscribe.cur_notify;
            ESP_LOGI(TAG, "app %s notificações", s_subscribed ? "assinou" : "cancelou");
            if (s_subscribed) {  // sincroniza o estado atual imediatamente
                xSemaphoreTake(s_lock, portMAX_DELAY);
                s_last[1] = s_seq++;
                notify_locked(s_last);
                xSemaphoreGive(s_lock);
            }
        }
        break;
    case BLE_GAP_EVENT_ADV_COMPLETE:
        advertise();
        break;
    case BLE_GAP_EVENT_MTU:
        ESP_LOGI(TAG, "MTU=%d", e->mtu.value);
        break;
    default:
        break;
    }
    return 0;
}

static void advertise(void) {
    struct ble_hs_adv_fields f = {0};
    f.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    f.uuids128 = (ble_uuid128_t *)&SVC_UUID;
    f.num_uuids128 = 1;
    f.uuids128_is_complete = 1;
    int rc = ble_gap_adv_set_fields(&f);
    if (rc != 0) { ESP_LOGE(TAG, "adv_set_fields rc=%d", rc); return; }

    struct ble_hs_adv_fields rsp = {0};
    const char *name = ble_svc_gap_device_name();
    rsp.name = (uint8_t *)name;
    rsp.name_len = strlen(name);
    rsp.name_is_complete = 1;
    rc = ble_gap_adv_rsp_set_fields(&rsp);
    if (rc != 0) { ESP_LOGE(TAG, "adv_rsp_set_fields rc=%d", rc); return; }

    struct ble_gap_adv_params p = {0};
    p.conn_mode = BLE_GAP_CONN_MODE_UND;
    p.disc_mode = BLE_GAP_DISC_MODE_GEN;
    p.itvl_min = BLE_GAP_ADV_ITVL_MS(50);
    p.itvl_max = BLE_GAP_ADV_ITVL_MS(100);
    rc = ble_gap_adv_start(s_own_addr_type, NULL, BLE_HS_FOREVER, &p, gap_event, NULL);
    if (rc != 0 && rc != BLE_HS_EALREADY) ESP_LOGE(TAG, "adv_start rc=%d", rc);
    else ESP_LOGI(TAG, "anunciando como \"%s\"", name);
}

static void on_sync(void) {
    int rc = ble_hs_util_ensure_addr(0);
    if (rc == 0) rc = ble_hs_id_infer_auto(0, &s_own_addr_type);
    if (rc != 0) { ESP_LOGE(TAG, "endereço BLE rc=%d", rc); return; }
    advertise();
}

static void on_reset(int reason) { ESP_LOGW(TAG, "host resetado, motivo=%d", reason); }

static void host_task(void *param) {
    nimble_port_run();
    nimble_port_freertos_deinit();
}

void jarvis_ble_start(void) {
    s_lock = xSemaphoreCreateMutex();
    jv_encode(s_last, JV_EVT_HB_UP, 0, 0);
    ESP_ERROR_CHECK(nimble_port_init());
    ble_hs_cfg.sync_cb = on_sync;
    ble_hs_cfg.reset_cb = on_reset;
    ble_svc_gap_init();
    ble_svc_gatt_init();
    ESP_ERROR_CHECK(ble_gatts_count_cfg(GATT_SVCS) == 0 ? ESP_OK : ESP_FAIL);
    ESP_ERROR_CHECK(ble_gatts_add_svcs(GATT_SVCS) == 0 ? ESP_OK : ESP_FAIL);
    ble_svc_gap_device_name_set("Jarvis");
    nimble_port_freertos_init(host_task);
}

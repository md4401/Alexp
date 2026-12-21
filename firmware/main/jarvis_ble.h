#pragma once
#include <stdbool.h>
#include "jarvis_proto.h"

// Inicia NimBLE, o serviço GATT do Jarvis e a propaganda ("Jarvis").
void jarvis_ble_start(void);
// Publica um evento do botão (notifica o app se estiver inscrito).
void jarvis_ble_send_event(jv_event_t ev);
bool jarvis_ble_connected(void);

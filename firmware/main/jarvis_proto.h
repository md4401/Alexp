// Protocolo do botão (lógica pura, sem dependências do ESP-IDF — testável no PC).
//
// Característica "button" (READ + NOTIFY), pacote de 6 bytes:
//   [0] evento: 1=PRESS  2=RELEASE  3=HEARTBEAT (botão solto)  4=HEARTBEAT (botão preso)
//   [1] contador de sequência (uint8, incrementa a cada pacote)
//   [2..5] uptime do ESP em ms (uint32 little-endian)
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define JV_PACKET_LEN 6

typedef enum {
    JV_EVT_PRESS = 1,
    JV_EVT_RELEASE = 2,
    JV_EVT_HB_UP = 3,
    JV_EVT_HB_DOWN = 4,
} jv_event_t;

void jv_encode(uint8_t out[JV_PACKET_LEN], jv_event_t ev, uint8_t seq, uint32_t uptime_ms);
bool jv_decode(const uint8_t *in, size_t len, jv_event_t *ev, uint8_t *seq, uint32_t *uptime_ms);

// Debounce por tempo estável.
typedef struct {
    bool stable;        // estado estável atual (true = pressionado)
    bool candidate;     // leitura em avaliação
    uint32_t since_ms;  // desde quando a leitura candidata está igual
    uint32_t debounce_ms;
} jv_debounce_t;

void jv_debounce_init(jv_debounce_t *d, uint32_t debounce_ms);
// Retorna JV_EVT_PRESS / JV_EVT_RELEASE quando o estado estável muda, ou 0.
int jv_debounce_update(jv_debounce_t *d, bool raw_pressed, uint32_t now_ms);

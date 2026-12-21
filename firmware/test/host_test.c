// Testes de lógica pura no PC:  gcc -Wall -Wextra -I../main host_test.c ../main/jarvis_proto.c -o host_test && ./host_test
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "jarvis_proto.h"

static int fails;
#define CHECK(c) do { if (!(c)) { printf("FALHA linha %d: %s\n", __LINE__, #c); fails++; } } while (0)

static void test_encode_decode(void) {
    uint8_t p[JV_PACKET_LEN];
    jv_encode(p, JV_EVT_PRESS, 7, 0x01020304u);
    const uint8_t golden[] = {1, 7, 0x04, 0x03, 0x02, 0x01};   // mesmos vetores do teste Kotlin
    CHECK(memcmp(p, golden, 6) == 0);
    jv_event_t ev; uint8_t seq; uint32_t t;
    CHECK(jv_decode(p, 6, &ev, &seq, &t));
    CHECK(ev == JV_EVT_PRESS && seq == 7 && t == 0x01020304u);
    CHECK(!jv_decode(p, 5, &ev, &seq, &t));
    p[0] = 9; CHECK(!jv_decode(p, 6, &ev, &seq, &t));
    p[0] = 0; CHECK(!jv_decode(p, 6, &ev, &seq, &t));
}

static void test_debounce(void) {
    jv_debounce_t d; jv_debounce_init(&d, 30);
    // ruído curto não gera evento
    CHECK(jv_debounce_update(&d, true, 100) == 0);
    CHECK(jv_debounce_update(&d, false, 110) == 0);
    CHECK(jv_debounce_update(&d, false, 200) == 0);
    // quicar ao pressionar: só um PRESS depois de 30 ms estáveis
    CHECK(jv_debounce_update(&d, true, 300) == 0);
    CHECK(jv_debounce_update(&d, false, 305) == 0);
    CHECK(jv_debounce_update(&d, true, 310) == 0);
    CHECK(jv_debounce_update(&d, true, 335) == 0);
    CHECK(jv_debounce_update(&d, true, 340) == JV_EVT_PRESS);
    CHECK(jv_debounce_update(&d, true, 500) == 0);          // segurado: sem repetição
    CHECK(jv_debounce_update(&d, false, 600) == 0);
    CHECK(jv_debounce_update(&d, false, 629) == 0);
    CHECK(jv_debounce_update(&d, false, 630) == JV_EVT_RELEASE);
    CHECK(jv_debounce_update(&d, false, 700) == 0);
    // overflow do contador de ms
    jv_debounce_init(&d, 30);
    CHECK(jv_debounce_update(&d, true, 0xFFFFFFF0u) == 0);
    CHECK(jv_debounce_update(&d, true, 0x0000000Fu) == JV_EVT_PRESS);
}

int main(void) {
    test_encode_decode();
    test_debounce();
    puts(fails ? "FALHOU" : "host_test: tudo OK");
    return fails != 0;
}

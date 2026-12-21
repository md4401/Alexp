#include "jarvis_proto.h"

void jv_encode(uint8_t out[JV_PACKET_LEN], jv_event_t ev, uint8_t seq, uint32_t t) {
    out[0] = (uint8_t)ev;
    out[1] = seq;
    out[2] = (uint8_t)(t & 0xFF);
    out[3] = (uint8_t)((t >> 8) & 0xFF);
    out[4] = (uint8_t)((t >> 16) & 0xFF);
    out[5] = (uint8_t)((t >> 24) & 0xFF);
}

bool jv_decode(const uint8_t *in, size_t len, jv_event_t *ev, uint8_t *seq, uint32_t *t) {
    if (!in || len != JV_PACKET_LEN || in[0] < JV_EVT_PRESS || in[0] > JV_EVT_HB_DOWN) return false;
    *ev = (jv_event_t)in[0];
    *seq = in[1];
    *t = (uint32_t)in[2] | ((uint32_t)in[3] << 8) | ((uint32_t)in[4] << 16) | ((uint32_t)in[5] << 24);
    return true;
}

void jv_debounce_init(jv_debounce_t *d, uint32_t debounce_ms) {
    d->stable = false;
    d->candidate = false;
    d->since_ms = 0;
    d->debounce_ms = debounce_ms;
}

int jv_debounce_update(jv_debounce_t *d, bool raw, uint32_t now) {
    if (raw != d->candidate) {
        d->candidate = raw;
        d->since_ms = now;
        return 0;
    }
    if (d->candidate != d->stable && (uint32_t)(now - d->since_ms) >= d->debounce_ms) {
        d->stable = d->candidate;
        return d->stable ? JV_EVT_PRESS : JV_EVT_RELEASE;
    }
    return 0;
}

package app.jarvis

import java.util.UUID

enum class ButtonEvent(val code: Int) {
    PRESS(1), RELEASE(2), HEARTBEAT_UP(3), HEARTBEAT_DOWN(4);

    companion object {
        fun from(code: Int) = entries.firstOrNull { it.code == code }
    }
}

data class ButtonPacket(val event: ButtonEvent, val seq: Int, val uptimeMs: Long)

/** Protocolo GATT do ESP32 (veja firmware/main/jarvis_proto.h). */
object ButtonProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("7f0a0001-3c1e-4b6f-9d52-6a1f5a0c0b01")
    val BUTTON_UUID: UUID = UUID.fromString("7f0a0002-3c1e-4b6f-9d52-6a1f5a0c0b01")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val PACKET_LEN = 6

    fun parse(b: ByteArray?): ButtonPacket? {
        if (b == null || b.size != PACKET_LEN) return null
        val ev = ButtonEvent.from(b[0].toInt() and 0xFF) ?: return null
        val t = (b[2].toLong() and 0xFF) or ((b[3].toLong() and 0xFF) shl 8) or
            ((b[4].toLong() and 0xFF) shl 16) or ((b[5].toLong() and 0xFF) shl 24)
        return ButtonPacket(ev, b[1].toInt() and 0xFF, t)
    }
}

/**
 * Converte pacotes (inclusive heartbeats) em ações lógicas de pressionar/soltar.
 * - O 1º pacote após conectar só sincroniza o estado (não dispara gravação se o botão já estava preso).
 * - Heartbeat recupera PRESS/RELEASE perdidos; pacotes repetidos (mesma seq) são ignorados.
 */
class ButtonTracker(private val onPress: () -> Unit, private val onRelease: (synthetic: Boolean) -> Unit) {
    private var synced = false
    var held = false
        private set
    private var lastSeq = -1

    fun reset() { synced = false; held = false; lastSeq = -1 }

    fun onPacket(p: ButtonPacket) {
        if (p.seq == lastSeq) return
        lastSeq = p.seq
        val down = p.event == ButtonEvent.PRESS || p.event == ButtonEvent.HEARTBEAT_DOWN
        if (!synced) {
            synced = true
            if (p.event == ButtonEvent.PRESS) { held = true; onPress() } else held = down
            return
        }
        if (down && !held) { held = true; onPress() }
        else if (!down && held) { held = false; onRelease(false) }
    }

    /** Link BLE caiu: se o botão estava preso, encerra a gravação em curso. */
    fun onLinkLost() {
        if (held) { held = false; onRelease(true) }
        synced = false
        lastSeq = -1
    }
}

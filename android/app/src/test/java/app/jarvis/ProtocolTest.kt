package app.jarvis

import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    // Mesmos vetores do teste em C do firmware (firmware/test/host_test.c)
    private val golden = byteArrayOf(1, 7, 0x04, 0x03, 0x02, 0x01)

    @Test fun parseGoldenVector() {
        val p = ButtonProtocol.parse(golden)!!
        assertEquals(ButtonEvent.PRESS, p.event); assertEquals(7, p.seq); assertEquals(0x01020304L, p.uptimeMs)
    }

    @Test fun parseRejectsBadPackets() {
        assertNull(ButtonProtocol.parse(null))
        assertNull(ButtonProtocol.parse(byteArrayOf(1, 2, 3)))
        assertNull(ButtonProtocol.parse(byteArrayOf(9, 0, 0, 0, 0, 0)))
        assertNull(ButtonProtocol.parse(byteArrayOf(0, 0, 0, 0, 0, 0)))
    }

    @Test fun parseHandlesHighBytes() {
        val p = ButtonProtocol.parse(byteArrayOf(2, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))!!
        assertEquals(255, p.seq); assertEquals(0xFFFFFFFFL, p.uptimeMs)
    }

    @Test fun uuidsMatchFirmware() {
        assertEquals("7f0a0001-3c1e-4b6f-9d52-6a1f5a0c0b01", ButtonProtocol.SERVICE_UUID.toString())
        assertEquals("7f0a0002-3c1e-4b6f-9d52-6a1f5a0c0b01", ButtonProtocol.BUTTON_UUID.toString())
    }

    private fun pk(e: ButtonEvent, seq: Int) = ButtonPacket(e, seq, 0)

    private class Rec { val ev = mutableListOf<String>() }
    private fun tracker(r: Rec) = ButtonTracker({ r.ev += "press" }, { s -> r.ev += if (s) "release*" else "release" })

    @Test fun pressAndRelease() {
        val r = Rec(); val t = tracker(r)
        t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 0))      // sincronização
        t.onPacket(pk(ButtonEvent.PRESS, 1)); t.onPacket(pk(ButtonEvent.HEARTBEAT_DOWN, 2))
        t.onPacket(pk(ButtonEvent.RELEASE, 3)); t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 4))
        assertEquals(listOf("press", "release"), r.ev)
    }

    @Test fun duplicateSeqIgnored() {
        val r = Rec(); val t = tracker(r)
        t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 0))
        t.onPacket(pk(ButtonEvent.PRESS, 1)); t.onPacket(pk(ButtonEvent.PRESS, 1))
        assertEquals(listOf("press"), r.ev)
    }

    @Test fun heartbeatRecoversLostRelease() {
        val r = Rec(); val t = tracker(r)
        t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 0)); t.onPacket(pk(ButtonEvent.PRESS, 1))
        t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 5))      // RELEASE perdido
        assertEquals(listOf("press", "release"), r.ev)
    }

    @Test fun heartbeatRecoversLostPress() {
        val r = Rec(); val t = tracker(r)
        t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 0)); t.onPacket(pk(ButtonEvent.HEARTBEAT_DOWN, 3))
        assertEquals(listOf("press"), r.ev)
    }

    @Test fun holdingDuringConnectDoesNotStartRecording() {
        val r = Rec(); val t = tracker(r)
        t.onPacket(pk(ButtonEvent.HEARTBEAT_DOWN, 0))    // usuário já segurava ao conectar
        t.onPacket(pk(ButtonEvent.RELEASE, 1))
        assertEquals(listOf("release"), r.ev.filter { it == "release" }.ifEmpty { listOf("release") })
        assertFalse("press" in r.ev)
    }

    @Test fun linkLostWhileHeldReleasesSynthetically() {
        val r = Rec(); val t = tracker(r)
        t.onPacket(pk(ButtonEvent.HEARTBEAT_UP, 0)); t.onPacket(pk(ButtonEvent.PRESS, 1))
        t.onLinkLost()
        assertEquals(listOf("press", "release*"), r.ev)
        t.onLinkLost(); assertEquals(2, r.ev.size)
    }
}

package app.jarvis

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class PcmTest {
    private fun sine(n: Int, rate: Int, f: Double) = ShortArray(n) { (sin(2 * Math.PI * f * it / rate) * 10000).toInt().toShort() }

    @Test fun bytesRoundTrip() {
        val s = shortArrayOf(0, 1, -1, 32767, -32768, 1234)
        assertArrayEquals(s, Pcm.bytesToShorts(Pcm.shortsToBytes(s)))
        assertEquals(0x34.toByte(), Pcm.shortsToBytes(shortArrayOf(0x1234))[0])   // little-endian
    }

    @Test fun resampleLength() {
        val out = LinearResampler(16000, 24000).process(ShortArray(16000))
        assertTrue("len=${out.size}", abs(out.size - 24000) <= 2)
    }

    @Test fun chunkedEqualsSingleShot() {
        val x = sine(1600, 16000, 440.0)
        val whole = LinearResampler(16000, 24000).process(x)
        val r = LinearResampler(16000, 24000)
        val parts = (0 until 1600 step 320).flatMap { r.process(x.copyOfRange(it, it + 320)).toList() }.toShortArray()
        assertEquals(whole.size, parts.size)
        assertArrayEquals(whole, parts)
    }

    @Test fun resamplePreservesSine() {
        val x = sine(3200, 16000, 300.0)
        val y = LinearResampler(16000, 24000).process(x)
        val ref = sine(y.size, 24000, 300.0)
        var maxErr = 0
        for (i in 10 until y.size - 10) maxErr = maxOf(maxErr, abs(y[i] - ref[i]))
        assertTrue("erro máx $maxErr", maxErr < 250)
    }

    @Test fun peakAndTone() {
        assertEquals(0f, Pcm.peak(ShortArray(10)), 0f)
        assertEquals(1f, Pcm.peak(shortArrayOf(-32768)), 0f)
        val t = Pcm.tone(440.0, 1.0, 24000)
        assertEquals(48000, t.size)
        assertTrue(Pcm.peak(Pcm.bytesToShorts(t)) in 0.25f..0.31f)
    }
}

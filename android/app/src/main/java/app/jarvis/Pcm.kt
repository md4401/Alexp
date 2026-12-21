package app.jarvis

import kotlin.math.abs
import kotlin.math.sin

object Pcm {
    fun shortsToBytes(s: ShortArray, n: Int = s.size): ByteArray {
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            out[2 * i] = (s[i].toInt() and 0xFF).toByte()
            out[2 * i + 1] = ((s[i].toInt() shr 8) and 0xFF).toByte()
        }
        return out
    }

    fun bytesToShorts(b: ByteArray): ShortArray =
        ShortArray(b.size / 2) { i -> ((b[2 * i].toInt() and 0xFF) or (b[2 * i + 1].toInt() shl 8)).toShort() }

    /** Nível 0..1 (pico) para o medidor da tela. */
    fun peak(s: ShortArray, n: Int = s.size): Float {
        var m = 0
        for (i in 0 until n) m = maxOf(m, abs(s[i].toInt()))
        return (m / 32768f).coerceIn(0f, 1f)
    }

    fun tone(freq: Double, seconds: Double, rate: Int, amplitude: Double = 0.3): ByteArray {
        val n = (seconds * rate).toInt()
        val s = ShortArray(n) { i ->
            val fade = minOf(1.0, minOf(i, n - i) / (0.02 * rate)) // evita estalos
            (sin(2 * Math.PI * freq * i / rate) * amplitude * fade * Short.MAX_VALUE).toInt().toShort()
        }
        return shortsToBytes(s)
    }
}

/** Reamostragem linear com estado (sem descontinuidade nem deriva entre blocos; aritmética inteira exata). */
class LinearResampler(private val inRate: Int, private val outRate: Int) {
    private var pos = 0L        // posição em unidades de 1/outRate de amostra de entrada
    private var prev = 0

    fun process(inp: ShortArray): ShortArray {
        val n = inp.size
        if (n == 0) return ShortArray(0)
        val out = ShortArray((((n.toLong() * outRate - pos) / inRate)).toInt() + 2)
        val limit = (n - 1).toLong() * outRate
        var o = 0
        while (pos < limit) {
            val i = Math.floorDiv(pos, outRate.toLong()).toInt()
            val f = (pos - i.toLong() * outRate).toDouble() / outRate
            val a = if (i < 0) prev else inp[i].toInt()
            val b = inp[i + 1].toInt()
            out[o++] = (a + (b - a) * f).toInt().toShort()
            pos += inRate
        }
        pos -= n.toLong() * outRate
        prev = inp[n - 1].toInt()
        return out.copyOf(o)
    }
}

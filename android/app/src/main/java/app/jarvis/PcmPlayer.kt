package app.jarvis

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.LinkedBlockingQueue

/** Toca PCM16 mono 24 kHz no caminho de chamada (fone BT quando roteado). */
class PcmPlayer(private val preferred: () -> AudioDeviceInfo?) : PlayerPort {
    private class Item(val gen: Int, val data: ByteArray?, val end: (() -> Unit)?)

    private val queue = LinkedBlockingQueue<Item>()
    @Volatile private var gen = 0
    @Volatile private var track: AudioTrack? = null
    @Volatile var routedTo: AudioDeviceInfo? = null
        private set
    private var worker: Thread? = null

    private fun newTrack(): AudioTrack {
        val rate = 24000
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, rate * 2))       // 1 s
            .build()
        preferred()?.let { t.setPreferredDevice(it) }
        return t
    }

    private fun dispose(t: AudioTrack) {
        try { t.stop() } catch (_: Exception) {}
        t.release()
    }

    @Synchronized private fun ensureWorker() {
        if (worker?.isAlive == true) return
        worker = Thread({ loop() }, "player").also { it.isDaemon = true; it.start() }
    }

    private fun loop() {
        var t: AudioTrack? = null
        var tGen = -1
        var written = 0L
        var started = false
        while (true) {
            val item = try { queue.take() } catch (e: InterruptedException) { break }
            if (t != null && tGen != gen) { dispose(t); t = null; track = null }   // interrompido por stopNow()
            if (item.gen != gen) continue                                         // item obsoleto
            val data = item.data
            val end = item.end
            if (data != null) {
                if (t == null) { t = newTrack(); tGen = item.gen; track = t; written = 0; started = false }
                val n = t.write(data, 0, data.size)                                // bloqueia conforme o buffer
                if (n > 0) written += n
                // pré-buffer de 200 ms antes de começar, evita picotar
                if (!started && written >= 24000 * 2 / 5) { t.play(); started = true; routedTo = t.routedDevice }
            } else if (end != null) {
                if (t != null) {
                    if (!started) { t.play(); started = true; routedTo = t.routedDevice }
                    val total = written / 2
                    var waited = 0
                    while (item.gen == gen && t.playbackHeadPosition < total && waited < 600) { Thread.sleep(50); waited++ }
                    dispose(t); t = null; track = null
                }
                if (item.gen == gen) end()
            }
        }
    }

    override fun play(pcm24k: ByteArray) { ensureWorker(); queue.put(Item(gen, pcm24k, null)) }
    override fun finish(onDrained: () -> Unit) { ensureWorker(); queue.put(Item(gen, null, onDrained)) }

    override fun stopNow() {
        gen++
        queue.clear()
        try { track?.pause(); track?.flush() } catch (_: Exception) {}   // destrava um write bloqueado
        ensureWorker(); queue.put(Item(gen, null, null))                // acorda o worker para liberar a faixa
    }
}

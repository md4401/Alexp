package app.jarvis

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** Captura do microfone (do fone BT quando roteado) a 16 kHz e entrega PCM16 24 kHz (Realtime). */
class MicRecorder(
    private val preferred: () -> AudioDeviceInfo?,
    private val onLevel: (Float) -> Unit = {},
) : MicPort {
    @Volatile private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile var routedTo: AudioDeviceInfo? = null
        private set

    @SuppressLint("MissingPermission")
    override fun start(onChunk: (ByteArray) -> Unit): Boolean {
        if (record != null) return false
        val rate = 16000
        val frame = rate / 50                                  // 20 ms
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frame * 2 * 8))
        } catch (e: Exception) { return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        preferred()?.let { rec.setPreferredDevice(it) }
        try { rec.startRecording() } catch (e: Exception) { rec.release(); return false }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); return false }
        record = rec
        routedTo = rec.routedDevice
        val rs = LinearResampler(rate, 24000)
        thread = Thread({
            val buf = ShortArray(frame)
            while (record === rec) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { if (n < 0) break else continue }
                routedTo = rec.routedDevice
                onLevel(Pcm.peak(buf, n))
                onChunk(Pcm.shortsToBytes(rs.process(buf.copyOf(n))))
            }
        }, "mic").also { it.start() }
        return true
    }

    override fun stop() {
        val rec = record ?: return
        record = null
        thread?.join(300); thread = null
        runCatching { rec.stop() }
        rec.release()
    }
}

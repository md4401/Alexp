package app.jarvis

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

interface RealtimeListener {
    fun onReady()                                   // session.created recebido
    fun onResponseStarted(responseId: String?)
    fun onAudio(responseId: String?, pcm24k: ByteArray)
    fun onTranscript(role: String, text: String)    // "user" | "assistant"
    fun onResponseDone(responseId: String?, status: String?)
    fun onError(code: String?, message: String)
    fun onClosed(reason: String)
}

/** Porta para a conexão Realtime (permite fakes nos testes). Callbacks vêm de threads do OkHttp. */
interface Realtime {
    var listener: RealtimeListener?
    val isReady: Boolean
    fun connect(info: SessionInfo)
    fun sendAudio(pcm24k: ByteArray)
    fun commit()
    fun createResponse()
    fun cancelResponse()
    fun close()
}

class OkRealtime(
    private val http: OkHttpClient = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build(),
) : Realtime {
    override var listener: RealtimeListener? = null
    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var generation = 0
    override val isReady: Boolean get() = ready && ws != null

    override fun connect(info: SessionInfo) {
        close()
        // Credencial temporária no cabeçalho; a chave permanente da OpenAI nunca chega ao app.
        val req = Request.Builder().url(info.url).header("Authorization", "Bearer ${info.clientSecret}").build()
        val gen = ++generation
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { if (gen == generation) handle(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation) return
                ready = false; ws = null
                val code = response?.code
                listener?.onClosed(if (code != null) "falha HTTP $code" else (t.message ?: "falha de rede"))
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen != generation) return
                ready = false; ws = null
                listener?.onClosed("fechado ($code) $reason")
            }
        })
    }

    internal fun handle(text: String) {
        val ev = try { JSONObject(text) } catch (e: Exception) { return }
        when (ev.optString("type")) {
            "session.created" -> { ready = true; listener?.onReady() }
            "response.created" -> listener?.onResponseStarted(ev.optJSONObject("response")?.optString("id"))
            // GA: response.output_audio.delta; beta: response.audio.delta
            "response.output_audio.delta", "response.audio.delta" ->
                listener?.onAudio(ev.optString("response_id").ifEmpty { null }, Base64.getDecoder().decode(ev.optString("delta")))
            "response.output_audio_transcript.done", "response.audio_transcript.done" ->
                listener?.onTranscript("assistant", ev.optString("transcript"))
            "conversation.item.input_audio_transcription.completed" ->
                listener?.onTranscript("user", ev.optString("transcript"))
            "response.done" -> {
                val r = ev.optJSONObject("response")
                listener?.onResponseDone(r?.optString("id"), r?.optString("status"))
            }
            "error" -> {
                val e = ev.optJSONObject("error")
                listener?.onError(e?.optString("code")?.ifEmpty { null }, e?.optString("message") ?: "erro")
            }
        }
    }

    private fun send(o: JSONObject) { ws?.send(o.toString()) }

    override fun sendAudio(pcm24k: ByteArray) =
        send(JSONObject().put("type", "input_audio_buffer.append").put("audio", Base64.getEncoder().encodeToString(pcm24k)))
    override fun commit() = send(JSONObject().put("type", "input_audio_buffer.commit"))
    override fun createResponse() = send(JSONObject().put("type", "response.create"))
    override fun cancelResponse() = send(JSONObject().put("type", "response.cancel"))

    override fun close() {
        val w = ws
        generation++            // invalida callbacks da conexão antiga
        ws = null; ready = false
        w?.close(1000, "bye")
    }
}

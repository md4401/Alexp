package app.jarvis

/** Microfone: entrega blocos de PCM16 mono 24 kHz (já reamostrado). */
interface MicPort {
    fun start(onChunk: (ByteArray) -> Unit): Boolean
    fun stop()
}

/** Saída de áudio: PCM16 mono 24 kHz. */
interface PlayerPort {
    fun play(pcm24k: ByteArray)
    fun finish(onDrained: () -> Unit)   // chamado quando tudo que foi enfileirado terminou de tocar
    fun stopNow()
}

interface SessionPort {
    /** Bloqueante; chamado em thread de trabalho. */
    fun fetch(): SessionInfo
}

interface Scheduler {
    fun postMain(r: () -> Unit)                 // executa na thread principal
    fun postDelayed(ms: Long, r: () -> Unit): () -> Unit   // devolve função de cancelamento
    fun runBackground(r: () -> Unit)
    fun nowMs(): Long
}

interface PttUi {
    fun onState(state: PttController.State)
    fun onStatus(text: String)
    fun onTranscript(role: String, text: String)
    fun onLevelHint(bytesRecorded: Int)
}

/**
 * Fluxo push-to-talk: segurar BOOT → grava; soltar → commit + resposta por voz.
 * Todas as chamadas públicas devem vir da thread principal (use [Scheduler.postMain]).
 * Uma única conexão Realtime = uma conversa: o contexto é mantido entre perguntas.
 */
class PttController(
    private val mic: MicPort,
    private val player: PlayerPort,
    private val rt: Realtime,
    private val sessions: SessionPort,
    private val sched: Scheduler,
    private val ui: PttUi,
    private val maxRecordMs: Long = 30_000,
    private val minRecordMs: Long = 300,
) : RealtimeListener {

    enum class State { OFF, IDLE, LISTENING, WAITING, SPEAKING }

    var state = State.OFF
        private set
    private var wantConnected = false
    private var connecting = false
    private var opening = false                      // WebSocket aberto, aguardando session.created
    private var backoffMs = 1000L
    private var cancelReconnect: (() -> Unit)? = null
    private var cancelMax: (() -> Unit)? = null
    private var pending = ArrayList<ByteArray>()     // áudio gravado antes da conexão abrir
    private var recordedBytes = 0
    private var commitWhenReady = false
    private var currentResponse: String? = null
    private var discarding = false
    private var hadSession = false

    private fun set(s: State) { state = s; ui.onState(s) }

    // ---------- ciclo de vida ----------
    fun activate() {
        if (wantConnected) return
        wantConnected = true
        set(State.IDLE)
        rt.listener = this
        connectIfNeeded()
    }

    fun deactivate() {
        wantConnected = false
        cancelReconnect?.invoke(); cancelMax?.invoke()
        if (state == State.LISTENING) mic.stop()
        player.stopNow()
        rt.close(); opening = false
        pending.clear(); recordedBytes = 0
        set(State.OFF)
        ui.onStatus("Jarvis desativado")
    }

    private fun connectIfNeeded() {
        if (!wantConnected || connecting || opening || rt.isReady) return
        connecting = true
        ui.onStatus(if (hadSession) "Reconectando (nova conversa)…" else "Conectando à OpenAI…")
        sched.runBackground {
            val result = try { Result.success(sessions.fetch()) } catch (e: Exception) { Result.failure(e) }
            sched.postMain {
                connecting = false
                result.onSuccess { if (wantConnected) { opening = true; rt.connect(it) } }
                result.onFailure { scheduleReconnect("Servidor: ${it.message}") }
            }
        }
    }

    private fun scheduleReconnect(why: String) {
        if (!wantConnected) return
        ui.onStatus("$why — tentando de novo em ${backoffMs / 1000}s")
        cancelReconnect = sched.postDelayed(backoffMs) { connectIfNeeded() }
        backoffMs = (backoffMs * 2).coerceAtMost(15_000)
    }

    // ---------- botão ----------
    fun onPress() {
        if (!wantConnected) { ui.onStatus("Ative o Jarvis primeiro"); return }
        if (state == State.LISTENING) return
        if (state == State.WAITING || state == State.SPEAKING) {   // interrupção (barge-in)
            discarding = true
            player.stopNow()
            if (rt.isReady) rt.cancelResponse()
        }
        pending = ArrayList(); recordedBytes = 0; commitWhenReady = false
        if (!mic.start { chunk -> sched.postMain { onChunk(chunk) } }) {
            ui.onStatus("Não consegui abrir o microfone do fone")
            set(State.IDLE); return
        }
        set(State.LISTENING)
        ui.onStatus("Ouvindo… solte o botão ao terminar")
        cancelMax = sched.postDelayed(maxRecordMs) {
            ui.onStatus("Limite de ${maxRecordMs / 1000}s atingido")
            onRelease()
        }
        if (!rt.isReady) connectIfNeeded()
    }

    private fun onChunk(chunk: ByteArray) {
        if (state != State.LISTENING) return
        recordedBytes += chunk.size
        ui.onLevelHint(recordedBytes)
        if (rt.isReady) {
            flushPending(); rt.sendAudio(chunk)
        } else if (recordedBytes <= MAX_BUFFER_BYTES) {
            pending.add(chunk)
        }
    }

    private fun flushPending() {
        if (pending.isEmpty()) return
        pending.forEach { rt.sendAudio(it) }
        pending.clear()
    }

    fun onRelease() {
        if (state != State.LISTENING) return
        cancelMax?.invoke(); cancelMax = null
        mic.stop()
        val ms = recordedBytes / BYTES_PER_MS
        if (ms < minRecordMs) {
            pending.clear()
            set(State.IDLE); ui.onStatus("Pergunta muito curta (${ms} ms) — segure BOOT enquanto fala")
            return
        }
        set(State.WAITING)
        if (rt.isReady) submit() else {
            commitWhenReady = true
            ui.onStatus("Aguardando conexão para enviar…")
        }
    }

    private fun submit() {
        flushPending()
        rt.commit()
        rt.createResponse()
        ui.onStatus("Pensando…")
    }

    // ---------- eventos da Realtime (chegam em threads do OkHttp) ----------
    override fun onReady() = sched.postMain {
        backoffMs = 1000; opening = false
        ui.onStatus(if (hadSession) "Conectado (nova conversa — contexto anterior perdido)" else "Conectado à OpenAI")
        hadSession = true
        if (commitWhenReady && state == State.WAITING) { commitWhenReady = false; submit() }
    }

    override fun onResponseStarted(responseId: String?) = sched.postMain {
        currentResponse = responseId; discarding = false
    }

    override fun onAudio(responseId: String?, pcm24k: ByteArray) = sched.postMain {
        if (discarding || (responseId != null && currentResponse != null && responseId != currentResponse)) return@postMain
        if (state == State.WAITING) { set(State.SPEAKING); ui.onStatus("Falando…") }
        if (state == State.SPEAKING) player.play(pcm24k)
    }

    override fun onTranscript(role: String, text: String) = sched.postMain { if (text.isNotBlank()) ui.onTranscript(role, text) }

    override fun onResponseDone(responseId: String?, status: String?) = sched.postMain {
        if (discarding || (responseId != null && currentResponse != null && responseId != currentResponse)) return@postMain
        if (state == State.SPEAKING) {
            player.finish { sched.postMain { if (state == State.SPEAKING) { set(State.IDLE); ui.onStatus("Pronto — segure BOOT para perguntar") } } }
        } else if (state == State.WAITING) {
            set(State.IDLE); ui.onStatus("Sem resposta de áudio (status: $status)")
        }
    }

    override fun onError(code: String?, message: String) = sched.postMain {
        if (code == "response_cancel_not_active") return@postMain
        ui.onStatus("Erro da OpenAI: ${code ?: ""} $message".trim())
        if (state == State.WAITING) set(State.IDLE)
    }

    override fun onClosed(reason: String) = sched.postMain {
        opening = false
        if (!wantConnected) return@postMain
        if (state == State.SPEAKING || state == State.WAITING && !commitWhenReady) { player.stopNow(); set(State.IDLE) }
        scheduleReconnect("Conexão com a OpenAI encerrada ($reason)")
    }

    companion object {
        const val BYTES_PER_MS = 48              // 24 kHz * 2 bytes
        const val MAX_BUFFER_BYTES = 30 * 1000 * BYTES_PER_MS + 1
    }
}

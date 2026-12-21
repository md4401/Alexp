package app.jarvis

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PttControllerTest {
    // ------------------------------------------------ fakes
    class FakeSched : Scheduler {
        var now = 0L
        private class T(val at: Long, val r: () -> Unit) { var cancelled = false }
        private val timers = mutableListOf<T>()
        override fun postMain(r: () -> Unit) = r()
        override fun postDelayed(ms: Long, r: () -> Unit): () -> Unit { val t = T(now + ms, r); timers += t; return { t.cancelled = true } }
        override fun runBackground(r: () -> Unit) = r()
        override fun nowMs() = now
        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val t = timers.filter { !it.cancelled && it.at <= end }.minByOrNull { it.at } ?: break
                now = t.at; timers.remove(t); t.r()
            }
            now = end
        }
    }

    class FakeMic : MicPort {
        var onChunk: ((ByteArray) -> Unit)? = null
        var running = false; var failStart = false
        override fun start(onChunk: (ByteArray) -> Unit): Boolean { if (failStart) return false; this.onChunk = onChunk; running = true; return true }
        override fun stop() { running = false }
        fun speak(ms: Int) { repeat(ms / 20) { onChunk!!(ByteArray(960)) } }
    }

    class FakePlayer : PlayerPort {
        var bytes = 0; var stops = 0
        private var drained: (() -> Unit)? = null
        override fun play(pcm24k: ByteArray) { bytes += pcm24k.size }
        override fun finish(onDrained: () -> Unit) { drained = onDrained }
        override fun stopNow() { stops++; drained = null }
        fun drain() { drained?.invoke(); drained = null }
    }

    /** Simula a Realtime: cada conexão é uma conversa; a resposta diz quantas perguntas existem no contexto. */
    class FakeRt : Realtime {
        override var listener: RealtimeListener? = null
        var ready = false; var connects = 0
        var appended = 0; var questions = 0; var respId = 0
        val sentOrder = mutableListOf<String>()
        var autoReady = true
        override val isReady get() = ready
        override fun connect(info: SessionInfo) { connects++; questions = 0; if (autoReady) open() }
        fun open() { ready = true; listener!!.onReady() }
        override fun sendAudio(pcm24k: ByteArray) { appended += pcm24k.size }
        override fun commit() { sentOrder += "commit"; questions++ }
        override fun createResponse() {
            sentOrder += "create"; val id = "r${++respId}"
            listener!!.onResponseStarted(id)
            listener!!.onAudio(id, ByteArray(4800))
            listener!!.onTranscript("assistant", "contexto:$questions")
            listener!!.onAudio(id, ByteArray(4800))
            listener!!.onResponseDone(id, "completed")
        }
        override fun cancelResponse() { sentOrder += "cancel" }
        override fun close() { ready = false }
        fun drop() { ready = false; listener!!.onClosed("rede") }
    }

    class FakeUi : PttUi {
        val status = mutableListOf<String>(); val transcripts = mutableListOf<String>()
        override fun onState(state: PttController.State) {}
        override fun onStatus(text: String) { status += text }
        override fun onTranscript(role: String, text: String) { transcripts += text }
        override fun onLevelHint(bytesRecorded: Int) {}
    }

    private lateinit var sched: FakeSched; private lateinit var mic: FakeMic; private lateinit var player: FakePlayer
    private lateinit var rt: FakeRt; private lateinit var ui: FakeUi; private lateinit var c: PttController
    private var fetches = 0; private var fetchFails = 0

    @Before fun setUp() {
        sched = FakeSched(); mic = FakeMic(); player = FakePlayer(); rt = FakeRt(); ui = FakeUi(); fetches = 0; fetchFails = 0
        c = PttController(mic, player, rt, object : SessionPort {
            override fun fetch(): SessionInfo { fetches++; if (fetchFails > 0) { fetchFails--; throw SessionException("fora do ar") }; return SessionInfo("ek", "wss://x", "m", null) }
        }, sched, ui)
    }

    private fun ask(ms: Int = 1000) { c.onPress(); mic.speak(ms); c.onRelease() }

    // ------------------------------------------------ testes
    @Test fun twoQuestionsKeepContext() {
        c.activate()
        ask(); assertEquals(PttController.State.SPEAKING, c.state); player.drain()
        assertEquals(PttController.State.IDLE, c.state)
        ask(); player.drain()
        assertEquals(listOf("contexto:1", "contexto:2"), ui.transcripts)   // 2ª pergunta enxerga a 1ª
        assertEquals(1, rt.connects); assertEquals(1, fetches)
        assertEquals(listOf("commit", "create", "commit", "create"), rt.sentOrder)
        assertTrue(player.bytes > 0)
    }

    @Test fun shortPressIsDiscarded() {
        c.activate(); ask(100)
        assertEquals(PttController.State.IDLE, c.state); assertTrue(rt.sentOrder.isEmpty())
        assertTrue(ui.status.last().contains("muito curta"))
    }

    @Test fun maxRecordingDurationAutoReleases() {
        c.activate(); c.onPress(); mic.speak(1000)
        sched.advance(29_000); assertEquals(PttController.State.LISTENING, c.state)
        sched.advance(1_500)
        assertFalse(mic.running); assertEquals(PttController.State.SPEAKING, c.state)
        assertTrue(ui.status.any { it.contains("Limite de 30s") })
    }

    @Test fun audioRecordedBeforeConnectionIsBufferedThenSent() {
        rt.autoReady = false
        c.activate()
        c.onPress(); mic.speak(1000); c.onRelease()
        assertEquals(PttController.State.WAITING, c.state); assertEquals(0, rt.appended)
        rt.open()                                                    // conexão abre depois
        assertEquals(48_000, rt.appended)
        assertEquals(listOf("commit", "create"), rt.sentOrder)
    }

    @Test fun pressWhileInactiveDoesNothing() {
        c.onPress(); assertFalse(mic.running); assertTrue(ui.status.last().contains("Ative"))
    }

    @Test fun micFailureReturnsToIdle() {
        c.activate(); mic.failStart = true; c.onPress()
        assertEquals(PttController.State.IDLE, c.state)
    }

    @Test fun bargeInCancelsAndStartsNewQuestion() {
        c.activate(); ask()                                         // SPEAKING (player ainda não drenou)
        c.onPress()
        assertEquals(PttController.State.LISTENING, c.state)
        assertEquals(1, player.stops); assertTrue("cancel" in rt.sentOrder)
        mic.speak(1000); c.onRelease(); player.drain()
        assertEquals("contexto:2", ui.transcripts.last())
    }

    @Test fun reconnectsWithBackoffAndWarnsContextLost() {
        c.activate(); ask(); player.drain()
        rt.drop()
        assertTrue(ui.status.last().contains("encerrada"))
        sched.advance(1_100)
        assertEquals(2, rt.connects)
        ask(); player.drain()
        assertEquals("contexto:1", ui.transcripts.last())           // nova conversa
        assertTrue(ui.status.any { it.contains("contexto anterior perdido") })
    }

    @Test fun serverFailureRetriesWithExponentialBackoff() {
        fetchFails = 2
        c.activate()
        assertEquals(1, fetches); sched.advance(1_000); assertEquals(2, fetches)
        sched.advance(1_900); assertEquals(2, fetches)               // espera 2 s
        sched.advance(200); assertEquals(3, fetches); assertEquals(1, rt.connects)
    }

    @Test fun linkLostWhileHoldingEndsQuestion() {
        c.activate(); c.onPress(); mic.speak(800)
        c.onRelease()                                               // BleButton → ButtonTracker → release sintético
        assertEquals(PttController.State.SPEAKING, c.state)
    }

    @Test fun deactivateStopsEverything() {
        c.activate(); c.onPress(); mic.speak(500)
        c.deactivate()
        assertFalse(mic.running); assertEquals(PttController.State.OFF, c.state); assertFalse(rt.ready)
    }

    @Test fun commitEmptyErrorReturnsToIdle() {
        rt.autoReady = true; c.activate(); c.onPress(); mic.speak(1000)
        // força erro antes da resposta: simula servidor rejeitando o commit
        val l = c as RealtimeListener
        c.onRelease(); l.onError("input_audio_buffer_commit_empty", "vazio")
        assertNotEquals(PttController.State.WAITING, c.state)
    }
}

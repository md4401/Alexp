package app.jarvis

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class NetworkTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun base() = server.url("/").toString().trimEnd('/')   // http://localhost:PORT (rede local → permitido)

    @Test fun urlPolicy() {
        assertNull(UrlPolicy.check("https://exemplo.com"))
        assertNull(UrlPolicy.check("http://192.168.0.10:8080"))
        assertNull(UrlPolicy.check("http://localhost:8080"))
        assertNotNull(UrlPolicy.check("http://exemplo.com"))
        assertNotNull(UrlPolicy.check("ftp://exemplo.com"))
        assertNotNull(UrlPolicy.check("lixo"))
        assertNotNull(UrlPolicy.check("http://172.32.0.1"))
    }

    @Test fun sessionFetchOk() {
        server.enqueue(MockResponse().setBody("""{"clientSecret":"ek_abc","expiresAt":1790000000,"model":"gpt-realtime-2.1-mini","url":"wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1-mini"}"""))
        val s = SessionApi().fetch(base() + "/", "tok123")
        assertEquals("ek_abc", s.clientSecret); assertEquals(1790000000L, s.expiresAt)
        val req = server.takeRequest()
        assertEquals("/v1/realtime/session", req.path); assertEquals("POST", req.method)
        assertEquals("Bearer tok123", req.getHeader("Authorization"))
    }

    @Test fun sessionFetchErrors() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        val e = assertThrows(SessionException::class.java) { SessionApi().fetch(base(), "x") }
        assertTrue(e.message!!.contains("401")); assertEquals(401, e.httpCode)
        server.enqueue(MockResponse().setBody("""{"nada":1}"""))
        assertThrows(SessionException::class.java) { SessionApi().fetch(base(), "x") }
        assertThrows(SessionException::class.java) { SessionApi().fetch("http://exemplo.com", "x") }
        assertThrows(SessionException::class.java) { SessionApi().fetch(base(), " ") }
    }

    private class Events : RealtimeListener {
        val q = LinkedBlockingQueue<String>()
        val audio = LinkedBlockingQueue<ByteArray>()
        override fun onReady() { q.add("ready") }
        override fun onResponseStarted(responseId: String?) { q.add("started:$responseId") }
        override fun onAudio(responseId: String?, pcm24k: ByteArray) { audio.add(pcm24k); q.add("audio") }
        override fun onTranscript(role: String, text: String) { q.add("$role:$text") }
        override fun onResponseDone(responseId: String?, status: String?) { q.add("done:$status") }
        override fun onError(code: String?, message: String) { q.add("error:$code") }
        override fun onClosed(reason: String) { q.add("closed") }
        fun next(): String = q.poll(5, TimeUnit.SECONDS) ?: "TIMEOUT"
    }

    @Test fun realtimeProtocolOverWebSocket() {
        val received = LinkedBlockingQueue<String>()
        val headers = LinkedBlockingQueue<String?>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                ws.send("""{"type":"session.created","session":{}}""")
            }
            override fun onMessage(ws: WebSocket, text: String) {
                received.add(text)
                if (JSONObject(text).getString("type") == "response.create") {
                    val pcm = Base64.getEncoder().encodeToString(ByteArray(960) { 5 })
                    ws.send("""{"type":"response.created","response":{"id":"r1"}}""")
                    ws.send("""{"type":"response.output_audio.delta","response_id":"r1","delta":"$pcm"}""")
                    ws.send("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"oi"}""")
                    ws.send("""{"type":"response.output_audio_transcript.done","transcript":"olá"}""")
                    ws.send("""{"type":"response.done","response":{"id":"r1","status":"completed"}}""")
                    ws.send("""{"type":"error","error":{"code":"x","message":"boom"}}""")
                }
            }
        }))
        val rt = OkRealtime(OkHttpClient())
        val ev = Events(); rt.listener = ev
        rt.connect(SessionInfo("ek_secret", server.url("/v1/realtime?model=m").toString().replace("http", "ws"), "m", null))
        assertEquals("ready", ev.next()); assertTrue(rt.isReady)

        rt.sendAudio(ByteArray(960) { 1 }); rt.commit(); rt.createResponse()
        val sent = List(3) { JSONObject(received.poll(5, TimeUnit.SECONDS)!!) }
        assertEquals("input_audio_buffer.append", sent[0].getString("type"))
        assertEquals(960, Base64.getDecoder().decode(sent[0].getString("audio")).size)
        assertEquals("input_audio_buffer.commit", sent[1].getString("type"))
        assertEquals("response.create", sent[2].getString("type"))

        assertEquals("started:r1", ev.next()); assertEquals("audio", ev.next())
        assertEquals(960, ev.audio.poll()!!.size)
        assertEquals("user:oi", ev.next()); assertEquals("assistant:olá", ev.next())
        assertEquals("done:completed", ev.next()); assertEquals("error:x", ev.next())

        val upgrade: RecordedRequest = server.takeRequest()
        assertEquals("Bearer ek_secret", upgrade.getHeader("Authorization"))
        rt.close(); assertFalse(rt.isReady)
    }

    @Test fun realtimeConnectionFailureReportsClosed() {
        server.enqueue(MockResponse().setResponseCode(401))
        val rt = OkRealtime(OkHttpClient()); val ev = Events(); rt.listener = ev
        rt.connect(SessionInfo("ek_bad", server.url("/v1/realtime").toString().replace("http", "ws"), "m", null))
        assertEquals("closed", ev.next()); assertFalse(rt.isReady)
    }
}

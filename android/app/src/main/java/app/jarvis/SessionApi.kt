package app.jarvis

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

data class SessionInfo(val clientSecret: String, val url: String, val model: String, val expiresAt: Long?)

class SessionException(message: String, val httpCode: Int = 0) : IOException(message)

object UrlPolicy {
    /** HTTPS obrigatório; HTTP só para localhost/rede local (testes com o PC na mesma rede). */
    fun check(url: String): String? {
        val u = try { URI(url.trim()) } catch (e: Exception) { return "URL inválida" }
        val host = u.host ?: return "URL inválida"
        if (u.scheme == "https") return null
        if (u.scheme == "http" && isLocal(host)) return null
        return "Use https:// (http só é aceito para rede local)"
    }

    fun isLocal(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".local")) return true
        val p = host.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
    }
}

class SessionApi(private val http: OkHttpClient = defaultClient()) {
    /** Bloqueante — chame fora da thread principal. */
    fun fetch(serverUrl: String, appToken: String): SessionInfo {
        UrlPolicy.check(serverUrl)?.let { throw SessionException(it) }
        if (appToken.isBlank()) throw SessionException("Credencial do app não configurada")
        val req = Request.Builder()
            .url(serverUrl.trim().trimEnd('/') + "/v1/realtime/session")
            .header("Authorization", "Bearer ${appToken.trim()}")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        try {
            http.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    val msg = when (r.code) {
                        401 -> "Servidor recusou a credencial do app (401)"
                        429 -> "Muitas requisições ao servidor (429)"
                        502, 503 -> "Servidor não conseguiu falar com a OpenAI (${r.code}): " + runCatching { JSONObject(body).optString("detail") }.getOrDefault("")
                        else -> "Servidor respondeu ${r.code}"
                    }
                    throw SessionException(msg, r.code)
                }
                val j = try { JSONObject(body) } catch (e: Exception) { throw SessionException("Resposta do servidor inválida") }
                val secret = j.optString("clientSecret")
                val url = j.optString("url")
                if (secret.isEmpty() || url.isEmpty()) throw SessionException("Resposta do servidor sem credencial")
                return SessionInfo(secret, url, j.optString("model"), if (j.has("expiresAt") && !j.isNull("expiresAt")) j.optLong("expiresAt") else null)
            }
        } catch (e: SessionException) {
            throw e
        } catch (e: IOException) {
            throw SessionException("Sem conexão com o servidor: ${e.message}")
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }
}

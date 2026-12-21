package app.jarvis

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

class AndroidScheduler : Scheduler {
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newCachedThreadPool()
    override fun postMain(r: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) r() else main.post(r) }
    override fun postDelayed(ms: Long, r: () -> Unit): () -> Unit {
        val run = Runnable { r() }
        main.postDelayed(run, ms)
        return { main.removeCallbacks(run) }
    }
    override fun runBackground(r: () -> Unit) { bg.execute(r) }
    override fun nowMs() = System.currentTimeMillis()
}

/** Configuração local (privada do app). A chave da OpenAI NUNCA fica aqui — só a credencial do app. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    var serverUrl: String
        get() = sp.getString("server", null) ?: BuildConfig.DEFAULT_SERVER_URL
        set(v) { sp.edit().putString("server", v.trim()).apply() }
    var appToken: String
        get() = sp.getString("token", null) ?: BuildConfig.DEFAULT_APP_TOKEN
        set(v) { sp.edit().putString("token", v.trim()).apply() }
}

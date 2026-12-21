package app.jarvis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), PttUi {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var router: AudioRouter
    private lateinit var mic: MicRecorder
    private lateinit var player: PcmPlayer
    private lateinit var controller: PttController
    private var ble: BleButton? = null
    private var tracker: ButtonTracker? = null

    private lateinit var tvAudio: TextView
    private lateinit var tvBle: TextView
    private lateinit var tvState: TextView
    private lateinit var tvLog: TextView
    private lateinit var scroll: ScrollView
    private lateinit var meter: ProgressBar
    private var testing = false
    @Volatile private var level = 0f
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    // ---------------------------------------------------------------- ciclo de vida
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = Prefs(this)
        router = AudioRouter(this)
        mic = MicRecorder({ router.inputFor(router.active) }, { level = it })
        player = PcmPlayer { router.outputFor(router.active) }
        controller = PttController(mic, player, OkRealtime(), object : SessionPort {
            override fun fetch() = SessionApi().fetch(prefs.serverUrl, prefs.appToken)
        }, AndroidScheduler(), this)
        buildUi()
        if (!hasPermissions()) requestPermissions(requiredPermissions(), 1)
        main.post(refresher)
        log("Jarvis iniciado. Siga os passos 1 → 2 → 3.")
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        ble?.stop()
        controller.deactivate()
        router.release()
        super.onDestroy()
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun hasPermissions() = requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        log(if (hasPermissions()) "Permissões concedidas." else "Faltam permissões (microfone/Bluetooth): conceda em Configurações → Apps → Jarvis.")
    }

    // ---------------------------------------------------------------- UI
    private fun buildUi() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        fun text(size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
            textSize = size; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        fun button(label: String, onClick: () -> Unit) = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { onClick() } }

        root.addView(text(24f, true).apply { text = "Jarvis" })
        tvAudio = text().apply { text = "Áudio: (passo 1 pendente)" }
        tvBle = text().apply { text = "ESP/BLE: parado" }
        tvState = text(16f, true).apply { text = "Estado: desativado" }
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(tvAudio); root.addView(tvBle); root.addView(tvState); root.addView(meter)

        root.addView(button("1) Escolher e ativar o fone Bluetooth") { chooseHeadset() })
        root.addView(button("2a) Tom de teste no fone (ouvir)") { toneTest() })
        root.addView(button("2b) Gravar 4 s no fone e ouvir de volta") { loopbackTest() })
        root.addView(button("3) Ativar Jarvis (ESP + OpenAI)") { activateJarvis() })
        root.addView(button("Desativar") { deactivateJarvis() })
        root.addView(Button(this).apply {
            text = "Segurar para falar (teste sem o ESP)"; isAllCaps = false
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { controller.onPress(); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.performClick(); controller.onRelease(); true }
                    else -> false
                }
            }
        })
        root.addView(button("Servidor e credencial…") { settingsDialog() })
        tvLog = text(12f).apply { setTextIsSelectable(true); typeface = android.graphics.Typeface.MONOSPACE }
        root.addView(tvLog, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })
        scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }

    private fun log(msg: String) {
        tvLog.append("${clock.format(Date())}  $msg\n")
        val lines = tvLog.text.lines()
        if (lines.size > 300) tvLog.text = lines.takeLast(250).joinToString("\n")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Mostra qual dispositivo está REALMENTE em uso (não só o escolhido). */
    private val refresher = object : Runnable {
        override fun run() {
            val inDev = mic.routedTo
            val outDev = player.routedTo
            val warn = if (router.active != null && ((inDev != null && !AudioRouter.isBluetooth(inDev)) ||
                (outDev != null && !AudioRouter.isBluetooth(outDev)))) "\n⚠ Algum lado NÃO está no fone Bluetooth!" else ""
            tvAudio.text = "Fone escolhido: ${AudioRouter.describe(router.active)}\n" +
                "Rota de chamada do Android: ${router.currentCommunicationDevice()}\n" +
                "Entrada (mic) em uso: ${if (inDev == null) "— (aparece ao gravar)" else AudioRouter.describe(inDev)}\n" +
                "Saída (som) em uso: ${if (outDev == null) "— (aparece ao tocar)" else AudioRouter.describe(outDev)}" + warn
            meter.progress = (level * 100).toInt(); level *= 0.6f
            main.postDelayed(this, 150)
        }
    }

    // ---------------------------------------------------------------- passo 1: fone
    private fun chooseHeadset(then: (() -> Unit)? = null) {
        if (!hasPermissions()) { requestPermissions(requiredPermissions(), 1); return }
        val list = router.candidates()
        if (list.isEmpty()) {
            log("Nenhum fone Bluetooth com microfone disponível. Pareie e CONECTE o fone nas configurações de Bluetooth do Android e tente de novo.")
            return
        }
        val pick = { d: AudioDeviceInfo ->
            log("Ativando ${AudioRouter.describe(d)}…")
            router.activate(d) { ok, msg -> log(if (ok) "✔ $msg" else "✘ $msg"); if (ok) then?.invoke() }
        }
        if (list.size == 1) pick(list[0])
        else AlertDialog.Builder(this).setTitle("Qual fone?")
            .setItems(list.map { AudioRouter.describe(it) }.toTypedArray()) { _, i -> pick(list[i]) }.show()
    }

    private fun requireHeadset(action: () -> Unit) {
        if (router.active != null) action() else chooseHeadset(action)
    }

    // ---------------------------------------------------------------- passo 2: testes de áudio
    private fun toneTest() = requireHeadset {
        log("Tocando tom de 440 Hz por 1,5 s — você deve ouvir no fone.")
        player.play(Pcm.tone(440.0, 1.5, 24000))
        player.finish { main.post { log("Tom terminou. Ouviu no fone? Se não, veja a linha 'Saída em uso'.") } }
    }

    private fun loopbackTest() = requireHeadset {
        if (testing || controller.state != PttController.State.OFF) { log("Desative o Jarvis antes do teste."); return@requireHeadset }
        testing = true
        val buf = ByteArrayOutputStream()
        if (!mic.start { synchronized(buf) { buf.write(it) } }) { testing = false; log("✘ Não consegui abrir o microfone."); return@requireHeadset }
        log("Gravando 4 s — fale agora no microfone do fone…")
        main.postDelayed({
            mic.stop()
            val data = synchronized(buf) { buf.toByteArray() }
            val peak = Pcm.peak(Pcm.bytesToShorts(data))
            log("Gravado ${data.size / 48} ms, pico ${(peak * 100).toInt()}% — " +
                if (peak < 0.02f) "✘ praticamente silêncio: o microfone do fone não está captando." else "✔ captou voz. Tocando de volta…")
            player.play(data)
            player.finish { main.post { testing = false; log("Reprodução terminou.") } }
        }, 4000)
    }

    // ---------------------------------------------------------------- passo 3: Jarvis
    private fun activateJarvis() = requireHeadset {
        if (prefs.serverUrl.isBlank() || prefs.appToken.isBlank()) { log("Configure o servidor e a credencial primeiro."); settingsDialog(); return@requireHeadset }
        UrlPolicy.check(prefs.serverUrl)?.let { log("✘ $it"); return@requireHeadset }
        val t = ButtonTracker(
            onPress = { log("BOOT pressionado"); controller.onPress() },
            onRelease = { synthetic -> log(if (synthetic) "Conexão BLE caiu com BOOT pressionado — encerrando pergunta" else "BOOT solto"); controller.onRelease() },
        )
        tracker = t
        ble?.stop()
        ble = BleButton(this, { t.onPacket(it) }, { t.onLinkLost() }, { s -> tvBle.text = "ESP/BLE: $s" })
        ble!!.start()
        controller.activate()
    }

    private fun deactivateJarvis() {
        ble?.stop(); ble = null
        controller.deactivate()
    }

    // ---------------------------------------------------------------- PttUi
    override fun onState(state: PttController.State) {
        tvState.text = "Estado: " + when (state) {
            PttController.State.OFF -> "desativado"
            PttController.State.IDLE -> "pronto — segure BOOT e pergunte"
            PttController.State.LISTENING -> "🎙 ouvindo…"
            PttController.State.WAITING -> "⏳ aguardando resposta…"
            PttController.State.SPEAKING -> "🔊 respondendo…"
        }
    }
    override fun onStatus(text: String) = log(text)
    override fun onTranscript(role: String, text: String) = log(if (role == "user") "Você: $text" else "Jarvis: $text")
    override fun onLevelHint(bytesRecorded: Int) {}

    // ---------------------------------------------------------------- configurações
    private fun settingsDialog() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, 0) }
        val url = EditText(this).apply { hint = "https://seu-servico.exemplo.com"; setText(prefs.serverUrl); inputType = InputType.TYPE_TEXT_VARIATION_URI }
        val tok = EditText(this).apply {
            hint = "credencial do app (APP_TOKENS do servidor)"; setText(prefs.appToken)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(url); box.addView(tok)
        AlertDialog.Builder(this).setTitle("Servidor do Jarvis").setView(box)
            .setPositiveButton("Salvar") { _, _ ->
                val err = UrlPolicy.check(url.text.toString())
                if (err != null) { log("✘ $err"); return@setPositiveButton }
                prefs.serverUrl = url.text.toString(); prefs.appToken = tok.text.toString()
                log("Servidor salvo: ${prefs.serverUrl}")
            }.setNegativeButton("Cancelar", null).show()
    }
}

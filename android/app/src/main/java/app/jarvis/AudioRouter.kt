package app.jarvis

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Roteia o áudio de comunicação (microfone + fone) para o fone Bluetooth pareado.
 * Microfone de fone BT só existe no perfil de chamada (HFP/SCO ou LE Audio); por isso o modo
 * MODE_IN_COMMUNICATION — nesse modo a qualidade do fone cai para a de uma ligação (banda estreita).
 */
class AudioRouter(private val ctx: Context) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var scoReceiver: BroadcastReceiver? = null
    var active: AudioDeviceInfo? = null
        private set

    companion object {
        fun isBluetooth(d: AudioDeviceInfo): Boolean = when (d.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> false
            else -> Build.VERSION.SDK_INT >= 31 && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }

        fun typeName(t: Int): String = when (t) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO/HFP"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "microfone do celular"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "fone de ouvido do celular (chamada)"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "alto-falante do celular"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "fone com fio"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "fone com fio"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "headset USB"
            else -> if (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET) "Bluetooth LE Audio" else "tipo $t"
        }

        @SuppressLint("MissingPermission")
        fun describe(d: AudioDeviceInfo?): String =
            if (d == null) "(nenhum)" else "${d.productName} — ${typeName(d.type)}"
    }

    /** Fones Bluetooth utilizáveis para chamada. */
    @SuppressLint("NewApi")
    fun candidates(): List<AudioDeviceInfo> =
        if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.filter { isBluetooth(it) }
        else am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { isBluetooth(it) }

    fun inputFor(d: AudioDeviceInfo?): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { isBluetooth(it) && (d == null || it.address == d.address) }

    fun outputFor(d: AudioDeviceInfo?): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { isBluetooth(it) && (d == null || it.address == d.address) }

    /** Ativa o fone para chamada. [done] roda na thread principal. */
    @SuppressLint("NewApi", "MissingPermission")
    @Suppress("DEPRECATION")
    fun activate(device: AudioDeviceInfo, done: (ok: Boolean, message: String) -> Unit) {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            if (!am.setCommunicationDevice(device)) {
                am.mode = AudioManager.MODE_NORMAL
                done(false, "O Android recusou rotear para ${describe(device)}"); return
            }
            var tries = 0
            lateinit var check: Runnable
            check = Runnable {
                if (am.communicationDevice?.id == device.id) {
                    active = device
                    main.postDelayed({ done(true, "Roteado para ${describe(device)}") }, 600) // tempo do link SCO subir
                } else if (++tries < 30) main.postDelayed(check, 100)
                else { done(false, "Timeout ativando ${describe(device)}") }
            }
            main.post(check)
        } else {
            val rx = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    if (i?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                        unregister(); active = device
                        done(true, "SCO conectado em ${describe(device)}")
                    }
                }
            }
            scoReceiver = rx
            ctx.registerReceiver(rx, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
            am.startBluetoothSco(); am.isBluetoothScoOn = true
            main.postDelayed({
                if (scoReceiver != null) { unregister(); done(false, "Timeout conectando SCO") }
            }, 5000)
        }
    }

    private fun unregister() { scoReceiver?.let { runCatching { ctx.unregisterReceiver(it) } }; scoReceiver = null }

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    fun release() {
        unregister()
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        else { am.stopBluetoothSco(); am.isBluetoothScoOn = false }
        am.mode = AudioManager.MODE_NORMAL
        active = null
    }

    @SuppressLint("NewApi")
    fun currentCommunicationDevice(): String =
        if (Build.VERSION.SDK_INT >= 31) describe(am.communicationDevice) else if (@Suppress("DEPRECATION") am.isBluetoothScoOn) "Bluetooth SCO ligado" else "(padrão)"
}

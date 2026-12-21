package app.jarvis

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid

/** Cliente BLE: procura o "Jarvis", assina as notificações do botão e reconecta sozinho. */
@SuppressLint("MissingPermission")   // permissões verificadas na MainActivity antes de start()
class BleButton(
    private val ctx: Context,
    private val onPacket: (ButtonPacket) -> Unit,
    private val onLinkLost: () -> Unit,
    private val onState: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var running = false
    private var scanning = false
    private var lastPacketAt = 0L

    private val adapter: BluetoothAdapter? get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            if (gatt != null && lastPacketAt != 0L && System.currentTimeMillis() - lastPacketAt > 7000) {
                onState("Sem sinal do ESP há 7 s — reconectando")
                gatt?.disconnect()   // dispara onConnectionStateChange
            }
            main.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (running) return
        running = true
        main.postDelayed(watchdog, 1000)
        scan()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
        onState("BLE parado")
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!running || gatt != null) return
            stopScan()
            onState("ESP encontrado (${result.device.address}); conectando…")
            connect(result.device)
        }
        override fun onScanFailed(errorCode: Int) {
            scanning = false
            onState("Falha na busca BLE (código $errorCode); tentando de novo")
            main.postDelayed({ if (running) scan() }, 3000)
        }
    }

    private fun scan() {
        val a = adapter
        if (a == null || !a.isEnabled) { onState("Bluetooth desligado — ligue o Bluetooth"); main.postDelayed({ if (running) scan() }, 3000); return }
        if (scanning || gatt != null) return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(ButtonProtocol.SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanning = true
        onState("Procurando o ESP \"Jarvis\"…")
        a.bluetoothLeScanner?.startScan(listOf(filter), settings, scanCb)
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCb) }
    }

    private fun connect(d: BluetoothDevice) {
        gatt = d.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { onState("Conectado ao ESP; descobrindo serviços…") }
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                g.close()
                main.post {
                    if (gatt === g) gatt = null
                    lastPacketAt = 0
                    onLinkLost()
                    if (running) { onState("ESP desconectado — procurando de novo"); main.postDelayed({ if (running) scan() }, 800) }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val ch = g.getService(ButtonProtocol.SERVICE_UUID)?.getCharacteristic(ButtonProtocol.BUTTON_UUID)
            if (ch == null) { main.post { onState("Serviço do Jarvis não encontrado no ESP") }; g.disconnect(); return }
            g.setCharacteristicNotification(ch, true)
            val cccd = ch.getDescriptor(ButtonProtocol.CCCD_UUID)
            if (cccd == null) { main.post { onState("ESP sem descritor de notificação") }; g.disconnect(); return }
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, android.bluetooth.BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            else legacyEnable(g, cccd)
        }

        @Suppress("DEPRECATION")
        private fun legacyEnable(g: BluetoothGatt, cccd: android.bluetooth.BluetoothGattDescriptor) {
            cccd.value = android.bluetooth.BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: android.bluetooth.BluetoothGattDescriptor, status: Int) {
            main.post {
                lastPacketAt = System.currentTimeMillis()
                onState(if (status == 0) "ESP conectado — botão BOOT ativo" else "Falha ao assinar o botão (status $status)")
            }
        }

        // Android 13+
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = handle(value)

        // Android ≤ 12
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) handle(c.value)
        }

        private fun handle(v: ByteArray?) {
            val p = ButtonProtocol.parse(v) ?: return
            main.post { lastPacketAt = System.currentTimeMillis(); onPacket(p) }
        }
    }
}

package uk.co.t60explorer

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.view.ViewGroup
import android.widget.*
import java.util.ArrayDeque

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private val adapter by lazy { (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter }
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private val found = linkedMapOf<String, BluetoothDevice>()
    private val report = StringBuilder("T60 Explorer v0.2 diagnostic report\n")
    private val handler = Handler(Looper.getMainLooper())
    private val readQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private val notificationQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private var readsRemaining = 0
    private var notificationsRemaining = 0

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            val d = result.device
            val address = try { d.address } catch (_: SecurityException) { "unknown" }
            found[address] = d
            val advertisedName = result.scanRecord?.deviceName
            val rssi = result.rssi
            runOnUiThread {
                status.text = "Found ${found.size} device(s). Tap your T60."
                renderDevices()
            }
            report.append("Seen: ${advertisedName ?: "unnamed"} ($address), RSSI=$rssi dBm\n")
        }
        override fun onScanFailed(errorCode: Int) {
            runOnUiThread { status.text = "Scan failed: $errorCode. Check Nearby devices permission and disconnect GloryFit." }
            report.append("Scan failed: $errorCode\n")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        requestNeededPermissions()
    }

    private fun buildUi() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 28, 24, 20); setBackgroundColor(0xFF101820.toInt()) }
        val title = TextView(this).apply { text = "T60 EXPLORER"; textSize = 26f; setTextColor(0xFFFFFFFF.toInt()) }
        status = TextView(this).apply { text = "Ready. Disconnect the watch in GloryFit temporarily, then scan."; textSize = 15f; setTextColor(0xFFB8D7E8.toInt()); setPadding(0, 12, 0, 16) }
        root.addView(title); root.addView(status)
        addButton("SCAN FOR WATCHES") { startScan() }
        addButton("STOP SCAN") { stopScan() }
        addButton("READ SAFE DEVICE INFO") { readDeviceInfo() }
        addButton("LISTEN FOR WATCH DATA") { listenForWatchData() }
        addButton("EXPORT DIAGNOSTIC REPORT") { exportReport() }
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun addButton(label: String, action: () -> Unit) {
        val b = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } }
        root.addView(b, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun requestNeededPermissions() {
        val needed = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7)
    }

    private fun startScan() {
        if (!hasPermissions()) { requestNeededPermissions(); status.text = "Allow Nearby devices permission, then scan again."; return }
        if (!adapter.isEnabled) { status.text = "Turn Bluetooth on first."; return }
        stopScan()
        found.clear(); list.removeAllViews()
        report.append("\nScan started\n")
        try {
            scanner = adapter.bluetoothLeScanner
            scanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
            status.text = "Scanning for 15 seconds…"
            handler.postDelayed({ stopScan(); status.text = "Scan finished. Found ${found.size} device(s)." }, 15000)
        } catch (e: Exception) { status.text = "Could not start scan: ${e.message}" }
    }

    private fun stopScan() {
        try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
    }

    private fun renderDevices() {
        list.removeAllViews()
        found.forEach { (address, device) ->
            val name = try { device.name ?: "Unnamed BLE device" } catch (_: SecurityException) { "BLE device" }
            val b = Button(this).apply {
                text = "$name\n$address"
                isAllCaps = false
                setOnClickListener { connect(device, name, address) }
            }
            list.addView(b)
        }
    }

    private fun connect(device: BluetoothDevice, name: String, address: String) {
        stopScan()
        status.text = "Connecting to $name…"
        report.append("\nDevice selected: $name ($address)\n")
        try {
            gatt?.close()
            gatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) { status.text = "Connection error: ${e.message}" }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
            runOnUiThread {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    status.text = "Connected. Discovering GATT services…"
                    report.append("Connected; discovering services\n")
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    status.text = "Disconnected (status $statusCode)."
                    report.append("Disconnected; status=$statusCode\n")
                    readQueue.clear()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
            runOnUiThread {
                if (statusCode != BluetoothGatt.GATT_SUCCESS) { status.text = "Service discovery failed: $statusCode"; return@runOnUiThread }
                showServices(g)
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, statusCode: Int) {
            handleRead(g, characteristic, value, statusCode)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotification(characteristic, value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            handleNotification(characteristic, characteristic.value ?: byteArrayOf())
        }

        @Suppress("DEPRECATION")
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, statusCode: Int) {
            val characteristic = descriptor.characteristic
            report.append("SUBSCRIBE ${characteristic.uuid}: ${if (statusCode == BluetoothGatt.GATT_SUCCESS) "enabled" else "failed status=$statusCode"}\\n")
            notificationsRemaining--
            runOnUiThread {
                status.text = "Enabling watch data listeners… ${notificationsRemaining.coerceAtLeast(0)} left."
            }
            handler.postDelayed({ subscribeNext(g) }, 150)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, statusCode: Int) {
            handleRead(g, characteristic, characteristic.value ?: byteArrayOf(), statusCode)
        }
    }

    private fun showServices(g: BluetoothGatt) {
        list.removeAllViews()
        val sb = StringBuilder()
        g.services.forEach { service ->
            sb.append("\nSERVICE ${service.uuid}\n")
            val heading = TextView(this).apply { text = "SERVICE  ${service.uuid}"; textSize = 16f; setTextColor(0xFF64D8CB.toInt()); setPadding(0, 18, 0, 6) }
            list.addView(heading)
            service.characteristics.forEach { ch ->
                val props = mutableListOf<String>()
                val p = ch.properties
                if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) props.add("READ")
                if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) props.add("WRITE")
                if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) props.add("WRITE_NO_RESPONSE")
                if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) props.add("NOTIFY")
                if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) props.add("INDICATE")
                val line = "${ch.uuid}\n${props.joinToString(" · ").ifEmpty { "No common properties" }}"
                sb.append("  $line\n")
                val item = TextView(this).apply { text = line; textSize = 14f; setTextColor(0xFFFFFFFF.toInt()); setPadding(8, 8, 8, 8) }
                list.addView(item)
            }
        }
        report.append(sb)
        status.text = "Connected. Found ${g.services.size} services. Tap READ SAFE DEVICE INFO to inspect readable values."
    }

    private fun listenForWatchData() {
        val g = gatt
        if (g == null || g.services.isEmpty()) { status.text = "Connect to the T60 first."; return }
        notificationQueue.clear()
        g.services.filter { it.uuid.toString().lowercase() !in setOf(
            "00001800-0000-1000-8000-00805f9b34fb",
            "00001801-0000-1000-8000-00805f9b34fb",
            "0000180f-0000-1000-8000-00805f9b34fb"
        ) }.forEach { service ->
            service.characteristics.forEach { ch ->
                val supportsNotify = ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                val supportsIndicate = ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
                if (supportsNotify || supportsIndicate) notificationQueue.add(ch)
            }
        }
        notificationsRemaining = notificationQueue.size
        report.append("\\nPASSIVE WATCH DATA LISTENING: found $notificationsRemaining proprietary notify/indicate characteristic(s).\\n")
        if (notificationsRemaining == 0) {
            status.text = "No proprietary notification characteristics found."
            return
        }
        status.text = "Enabling $notificationsRemaining watch data listeners…"
        subscribeNext(g)
    }

    private fun subscribeNext(g: BluetoothGatt) {
        if (notificationQueue.isEmpty()) {
            status.text = "Listening for watch data. Use GloryFit or the watch, then export the report."
            report.append("Notification setup finished. Listening passively; no application commands or firmware commands were sent.\\n")
            return
        }
        val ch = notificationQueue.removeFirst()
        val descriptor = ch.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
        if (descriptor == null) {
            report.append("SUBSCRIBE SKIPPED ${ch.uuid}: CCCD descriptor missing\\n")
            notificationsRemaining--
            handler.postDelayed({ subscribeNext(g) }, 100)
            return
        }
        val enabled = try { g.setCharacteristicNotification(ch, true) } catch (_: Exception) { false }
        if (!enabled) {
            report.append("SUBSCRIBE FAILED ${ch.uuid}: local notification enable failed\\n")
            notificationsRemaining--
            handler.postDelayed({ subscribeNext(g) }, 100)
            return
        }
        val value = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 &&
            ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        @Suppress("DEPRECATION")
        runCatching {
            descriptor.value = value
            if (!g.writeDescriptor(descriptor)) {
                report.append("SUBSCRIBE FAILED ${ch.uuid}: descriptor write did not start\\n")
                notificationsRemaining--
                handler.postDelayed({ subscribeNext(g) }, 100)
            }
        }.onFailure {
            report.append("SUBSCRIBE FAILED ${ch.uuid}: ${it.message}\\n")
            notificationsRemaining--
            handler.postDelayed({ subscribeNext(g) }, 100)
        }
    }

    private fun handleNotification(ch: BluetoothGattCharacteristic, value: ByteArray) {
        val hex = value.joinToString(" ") { "%02X".format(it) }
        val ascii = value.map { b -> val n = b.toInt() and 0xFF; if (n in 32..126) n.toChar() else '.' }.joinToString("")
        report.append("NOTIFICATION ${ch.uuid} length=${value.size}\\n  HEX: ${hex.ifEmpty { "(empty)" }}\\n  ASCII: $ascii\\n")
        runOnUiThread {
            status.text = "Captured watch data from ${ch.uuid.toString().take(8)}… Export the report."
        }
    }

    private fun readDeviceInfo() {
        val g = gatt
        if (g == null || g.services.isEmpty()) { status.text = "Connect to the T60 first."; return }
        readQueue.clear()
        g.services.forEach { service ->
            service.characteristics.forEach { ch ->
                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) readQueue.add(ch)
            }
        }
        readsRemaining = readQueue.size
        report.append("\nREAD-ONLY CHARACTERISTIC INSPECTION (${readsRemaining} readable characteristics)\n")
        status.text = "Reading $readsRemaining readable characteristics…"
        readNext(g)
    }

    private fun readNext(g: BluetoothGatt) {
        if (readQueue.isEmpty()) {
            runOnUiThread { status.text = "Read-only inspection complete. Export the report." }
            report.append("Read-only inspection complete. No writes or firmware commands were sent.\n")
            return
        }
        val ch = readQueue.removeFirst()
        val started = try { g.readCharacteristic(ch) } catch (_: Exception) { false }
        if (!started) {
            report.append("READ NOT STARTED: ${ch.uuid}\n")
            readsRemaining--
            handler.postDelayed({ readNext(g) }, 120)
        }
    }

    private fun handleRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, statusCode: Int) {
        val hex = value.joinToString(" ") { "%02X".format(it) }
        val ascii = value.map { b -> val n = b.toInt() and 0xFF; if (n in 32..126) n.toChar() else '.' }.joinToString("")
        report.append("VALUE ${ch.uuid} status=$statusCode length=${value.size}\n")
        if (statusCode == BluetoothGatt.GATT_SUCCESS) report.append("  HEX: ${hex.ifEmpty { "(empty)" }}\n  ASCII: $ascii\n")
        else report.append("  READ ERROR\n")
        readsRemaining--
        runOnUiThread { status.text = "Reading characteristics… ${readsRemaining.coerceAtLeast(0)} left." }
        handler.postDelayed({ readNext(g) }, 120)
    }

    private fun hasPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= 31)
            checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        else checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun exportReport() {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "T60 Explorer diagnostic report")
            putExtra(Intent.EXTRA_TEXT, report.toString())
        }
        startActivity(Intent.createChooser(i, "Share diagnostic report"))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopScan()
        readQueue.clear()
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}

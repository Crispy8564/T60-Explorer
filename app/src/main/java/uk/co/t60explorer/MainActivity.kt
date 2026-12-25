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
import java.util.UUID

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var heartRate: TextView
    private lateinit var list: LinearLayout
    private val adapter by lazy { (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter }
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private val found = linkedMapOf<String, BluetoothDevice>()
    private val report = StringBuilder("T60 Explorer v0.4 diagnostic report\n")
    private val handler = Handler(Looper.getMainLooper())
    private val readQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private val notificationQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private var readsRemaining = 0
    private var notificationsRemaining = 0
    private val notificationCounts = linkedMapOf<String, Int>()
    private var listenerStartedAt = 0L
    private var autoRun = false
    private var autoConnectTriggered = false
    private val targetWatchAddress = "60:1D:B7:00:05:B5"
    private val scanTimeout = Runnable {
        stopScan()
        if (autoRun && !autoConnectTriggered) {
            status.text = "Scan finished. T60 not spotted automatically — tap it below if it appears."
            report.append("Auto scan finished without matching the known T60 address. Manual selection remains available.\n")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            val d = result.device
            val address = try { d.address } catch (_: SecurityException) { "unknown" }
            val isNew = !found.containsKey(address)
            found[address] = d
            val advertisedName = result.scanRecord?.deviceName
            val rssi = result.rssi
            if (isNew) {
                report.append("Seen: ${advertisedName ?: "unnamed"} ($address), RSSI=$rssi dBm\n")
                runOnUiThread {
                    if (!autoConnectTriggered) {
                        status.text = "Found ${found.size} device(s). Searching for your T60…"
                        renderDevices()
                    }
                }
            }
            if (autoRun && !autoConnectTriggered && address.equals(targetWatchAddress, ignoreCase = true)) {
                autoConnectTriggered = true
                runOnUiThread {
                    stopScan()
                    status.text = "T60 found. Connecting automatically…"
                    connect(d, advertisedName ?: "T60", address)
                }
            }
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
        heartRate = TextView(this).apply { text = "Heart rate: waiting for T60 data…"; textSize = 24f; setTextColor(0xFFFFFFFF.toInt()); setPadding(0, 8, 0, 16) }
        root.addView(heartRate)
        addButton("FULL AUTO SCAN — DO EVERYTHING") { startFullScan() }
        addButton("SCAN FOR WATCHES (MANUAL)") { autoRun = false; startScan() }
        addButton("STOP SCAN") { autoRun = false; stopScan() }
        addButton("READ SAFE DEVICE INFO") { readDeviceInfo() }
        addButton("LISTEN TO ALL WATCH SENSORS") { listenForWatchData() }
        addButton("ENABLE PHONE NOTIFICATION ACCESS") { openNotificationAccessSettings() }
        addButton("IMPORT CAPTURED PHONE NOTIFICATIONS") { importPhoneNotifications() }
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

    private fun startFullScan() {
        if (gatt != null) {
            try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
            gatt = null
        }
        autoRun = true
        autoConnectTriggered = false
        startScan()
    }

    private fun startScan() {
        if (!hasPermissions()) { requestNeededPermissions(); status.text = "Allow Nearby devices permission, then tap FULL AUTO SCAN again."; return }
        if (!adapter.isEnabled) { status.text = "Turn Bluetooth on first."; return }
        stopScan()
        found.clear()
        list.removeAllViews()
        report.append("\nBLE scan started (balanced mode, deduplicated UI updates)\n")
        try {
            scanner = adapter.bluetoothLeScanner
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                .setReportDelay(0)
                .build()
            scanner?.startScan(null, settings, scanCallback)
            status.text = if (autoRun) "Looking for your T60… (up to 12 seconds)" else "Scanning nearby Bluetooth devices…"
            handler.removeCallbacks(scanTimeout)
            handler.postDelayed(scanTimeout, 12000)
        } catch (e: Exception) {
            autoRun = false
            status.text = "Could not start scan: ${e.message}"
        }
    }

    private fun stopScan() {
        handler.removeCallbacks(scanTimeout)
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
                if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                    status.text = "Service discovery failed: $statusCode"
                    autoRun = false
                    return@runOnUiThread
                }
                showServices(g)
                if (autoRun) {
                    status.text = "T60 connected. Running read-only inspection…"
                    readDeviceInfo()
                }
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
            report.append("SUBSCRIBE ${characteristic.uuid}: ${if (statusCode == BluetoothGatt.GATT_SUCCESS) "enabled" else "failed status=$statusCode"}\n")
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
                val descriptorIds = ch.descriptors.joinToString { it.uuid.toString() }
                val line = "${ch.uuid}\n${props.joinToString(" · ").ifEmpty { "No common properties" }}" +
                    if (descriptorIds.isNotBlank()) "\nDescriptors: $descriptorIds" else "\nDescriptors: none exposed"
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
        notificationCounts.clear()
        listenerStartedAt = System.currentTimeMillis()

        // Passively subscribe to every sensor/data characteristic advertising
        // NOTIFY or INDICATE, including proprietary channels and battery data.
        g.services.forEach { service ->
            service.characteristics.forEach { ch ->
                val supportsNotify = ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                val supportsIndicate = ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
                if ((supportsNotify || supportsIndicate) && ch.uuid.toString().lowercase() != "00002a05-0000-1000-8000-00805f9b34fb") {
                    notificationQueue.add(ch)
                    notificationCounts[ch.uuid.toString()] = 0
                }
            }
        }
        notificationsRemaining = notificationQueue.size
        report.append("\nFULL PASSIVE SENSOR LISTENING: found $notificationsRemaining notify/indicate characteristics across all services.\n")
        report.append("Listener start epoch ms: $listenerStartedAt\n")
        if (notificationsRemaining == 0) {
            status.text = "No notification characteristics found."
            return
        }
        status.text = "Preparing $notificationsRemaining sensor listeners…"
        subscribeNext(g)
    }
    private fun subscribeNext(g: BluetoothGatt) {
        if (notificationQueue.isEmpty()) {
            report.append("Notification setup finished. Listening passively to all notify/indicate channels; no application commands or firmware commands were sent.\n")
            if (autoRun) {
                importPhoneNotifications()
                autoRun = false
                runOnUiThread { status.text = "FULL SCAN COMPLETE. Connected, inspected and listening for watch data. Export the report when ready." }
                report.append("FULL AUTO SCAN sequence completed. Phone notification import is local only; nothing was sent to the watch.\n")
            } else {
                runOnUiThread { status.text = "Listening to all watch sensors. Keep the heart-rate screen open, then export the report." }
            }
            return
        }
        val ch = notificationQueue.removeFirst()
        val descriptor = ch.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
        if (descriptor == null) {
            report.append("SUBSCRIBE SKIPPED ${ch.uuid}: CCCD descriptor missing\n")
            notificationsRemaining--
            handler.postDelayed({ subscribeNext(g) }, 100)
            return
        }
        val enabled = try { g.setCharacteristicNotification(ch, true) } catch (_: Exception) { false }
        if (!enabled) {
            report.append("SUBSCRIBE FAILED ${ch.uuid}: local notification enable failed\n")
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
                report.append("SUBSCRIBE FAILED ${ch.uuid}: descriptor write did not start\n")
                notificationsRemaining--
                handler.postDelayed({ subscribeNext(g) }, 100)
            }
        }.onFailure {
            report.append("SUBSCRIBE FAILED ${ch.uuid}: ${it.message}\n")
            notificationsRemaining--
            handler.postDelayed({ subscribeNext(g) }, 100)
        }
    }

    private fun handleNotification(ch: BluetoothGattCharacteristic, value: ByteArray) {
        val hex = value.joinToString(" ") { "%02X".format(it) }
        val ascii = value.map { b -> val n = b.toInt() and 0xFF; if (n in 32..126) n.toChar() else '.' }.joinToString("")
        val key = ch.uuid.toString()
        val count = (notificationCounts[key] ?: 0) + 1
        notificationCounts[key] = count
        val elapsed = (System.currentTimeMillis() - listenerStartedAt).coerceAtLeast(0)
        report.append("NOTIFICATION +${elapsed}ms channel=${key} count=${count} length=${value.size}\n  HEX: ${hex.ifEmpty { "(empty)" }}\n  ASCII: $ascii\n")

        // Experimental T60 decoder: observed 33F2 packets have the form E5 11 00 XX.
        // The user confirmed the final byte tracked the watch's displayed 64–67 BPM reading.
        // Keep this explicitly labelled as a candidate until more readings are cross-checked.
        if (key.lowercase() == "000033f2-0000-1000-8000-00805f9b34fb" &&
            value.size == 4 && (value[0].toInt() and 0xFF) == 0xE5 &&
            (value[1].toInt() and 0xFF) == 0x11 && (value[2].toInt() and 0xFF) == 0x00) {
            val candidateBpm = value[3].toInt() and 0xFF
            if (candidateBpm in 30..220) {
                report.append("T60_CANDIDATE_HEART_RATE bpm=$candidateBpm source=33F2 final_byte experimental=true\n")
                runOnUiThread {
                    heartRate.text = "Possible heart rate: $candidateBpm BPM"
                }
            }
        }

        // Decode standard Heart Rate Measurement packets if the watch exposes 0x2A37.
        if (key.lowercase() == "00002a37-0000-1000-8000-00805f9b34fb" && value.size >= 2) {
            val is16Bit = (value[0].toInt() and 0x01) != 0
            val bpm = if (is16Bit && value.size >= 3) {
                (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
            } else value[1].toInt() and 0xFF
            report.append("STANDARD_HEART_RATE bpm=${bpm}\n")
        }
        runOnUiThread {
            val active = notificationCounts.count { it.value > 0 }
            val total = notificationCounts.values.sum()
            status.text = "Captured $total update(s) across $active sensor channel(s). Keep using the watch; export when ready."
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
            report.append("Read-only characteristic inspection complete. No characteristic writes or firmware commands were sent.\n")
            if (autoRun) {
                runOnUiThread { status.text = "Read complete. Enabling all watch sensor listeners…" }
                listenForWatchData()
            } else {
                runOnUiThread { status.text = "Read-only inspection complete. Export the report." }
            }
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

    private fun openNotificationAccessSettings() {
        status.text = "Enable T60 Explorer under Notification access, then return here."
        startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
    }

    private fun importPhoneNotifications() {
        val prefs = getSharedPreferences("phone_notification_capture", MODE_PRIVATE)
        val entries = prefs.getString("recent_notifications", "") ?: ""
        if (entries.isBlank()) {
            status.text = "No phone notifications captured yet. Enable access, then receive a test notification."
            return
        }
        report.append("\nPHONE NOTIFICATIONS CAPTURED BY ANDROID (not yet sent to watch)\n")
        entries.split("\n").filter { it.isNotBlank() }.forEach { report.append(it).append("\n") }
        status.text = "Imported ${entries.split("\n").count { it.isNotBlank() }} phone notification(s) into the report. No data was sent to the watch."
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

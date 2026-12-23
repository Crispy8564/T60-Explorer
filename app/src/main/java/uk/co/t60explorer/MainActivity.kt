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

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private val adapter by lazy { (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter }
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private val found = linkedMapOf<String, BluetoothDevice>()
    private val report = StringBuilder("T60 Explorer report\n")
    private val handler = Handler(Looper.getMainLooper())
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            val d = result.device
            val address = try { d.address } catch (_: SecurityException) { "unknown" }
            found[address] = d
            runOnUiThread {
                status.text = "Found ${found.size} device(s). Tap your T60."
                renderDevices()
            }
        }
        override fun onScanFailed(errorCode: Int) {
            runOnUiThread { status.text = "Scan failed: $errorCode. Check Bluetooth permissions and disconnect GloryFit." }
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
        status = TextView(this).apply { text = "Ready. Temporarily disconnect the watch in GloryFit, then scan."; textSize = 15f; setTextColor(0xFFB8D7E8.toInt()); setPadding(0, 12, 0, 16) }
        root.addView(title); root.addView(status)
        addButton("SCAN FOR WATCHES") { startScan() }
        addButton("STOP SCAN") { stopScan() }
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
        report.append("Device: $name ($address)\n")
        try {
            gatt?.close()
            gatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
                    runOnUiThread {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            status.text = "Connected. Discovering GATT services…"
                            report.append("Connected; discovering services\n")
                            g.discoverServices()
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            status.text = "Disconnected (status $statusCode)."
                            report.append("Disconnected; status=$statusCode\n")
                        }
                    }
                }
                override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
                    runOnUiThread {
                        if (statusCode != BluetoothGatt.GATT_SUCCESS) { status.text = "Service discovery failed: $statusCode"; return@runOnUiThread }
                        showServices(g)
                    }
                }
            }, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) { status.text = "Connection error: ${e.message}" }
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
        status.text = "Connected. Found ${g.services.size} services. Read-only: no commands sent."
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
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}

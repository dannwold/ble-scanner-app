package com.dannwold.blescanner

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattConnectionSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BleDeviceInfo(
    val address: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<String>,
    val manufacturerData: String?,
    val serviceData: String?,
    val connectable: Boolean,
    val txPower: Int?,
    val advertiseFlags: Int?,
    val rawAdvertisementHex: String?,
    val lastSeenMillis: Long
)

data class GattCharacteristicInfo(
    val serviceUuid: String,
    val uuid: String,
    val properties: Int,
    val propertyNames: String
)

data class GattServiceInfo(
    val uuid: String,
    val characteristics: List<GattCharacteristicInfo>
)

class BleState {
    var devices by mutableStateOf<Map<String, BleDeviceInfo>>(emptyMap())
    var scanning by mutableStateOf(false)
    var scanError by mutableStateOf<String?>(null)

    var connectionStatus by mutableStateOf("Not connected")
    var connectedAddress by mutableStateOf<String?>(null)
    var services by mutableStateOf<List<GattServiceInfo>>(emptyList())
    var readValues by mutableStateOf<Map<String, String>>(emptyMap())

    private var gatt: BluetoothGatt? = null
    private val lock = Any()

    val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord
            val manufacturer = record?.manufacturerSpecificData?.let { data ->
                if (data.size() == 0) null else buildString {
                    for (i in 0 until data.size()) {
                        if (i > 0) append("\n")
                        append("Company 0x")
                        append(String.format(Locale.US, "%04X", data.keyAt(i)))
                        append(": ")
                        append(data.valueAt(i).toHex())
                    }
                }
            }
            val serviceData = record?.serviceData?.takeIf { it.isNotEmpty() }?.entries?.joinToString("\n") {
                "${it.key.uuid}: ${it.value.toHex()}"
            }
            val info = BleDeviceInfo(
                address = result.device.address,
                name = record?.deviceName,
                rssi = result.rssi,
                serviceUuids = record?.serviceUuids?.map { it.uuid.toString() } ?: emptyList(),
                manufacturerData = manufacturer,
                serviceData = serviceData,
                connectable = result.isConnectable,
                txPower = record?.txPowerLevel?.takeIf { it != Int.MIN_VALUE },
                advertiseFlags = record?.advertiseFlags?.takeIf { it != -1 },
                rawAdvertisementHex = record?.bytes?.toHex(),
                lastSeenMillis = System.currentTimeMillis()
            )
            synchronized(lock) {
                val previous = devices[info.address]
                val merged = if (previous != null && info.name == null) {
                    info.copy(name = previous.name)
                } else info
                devices = devices + (info.address to merged)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            scanError = "Scan failed (error $errorCode). Check that Bluetooth and Location services are on, then try again."
        }
    }

    fun startScan(context: Context) {
        val adapter = bluetoothAdapter(context)
        if (adapter == null) {
            scanError = "This device has no Bluetooth adapter."
            return
        }
        if (!adapter.isEnabled) {
            scanError = "Bluetooth is turned off. Turn it on, then tap Start scan."
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            scanError = "BLE scanner is unavailable right now (Bluetooth may be turning on/off)."
            return
        }
        scanError = null
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()
        try {
            scanner.startScan(null, settings, scanCallback)
            scanning = true
        } catch (e: SecurityException) {
            scanning = false
            scanError = "Missing Bluetooth permission: ${e.message}"
        }
    }

    fun stopScan(context: Context) {
        try {
            bluetoothAdapter(context)?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: SecurityException) {
            // Permission was revoked while scanning; nothing more to do.
        }
        scanning = false
    }

    fun clearDevices() {
        synchronized(lock) { devices = emptyMap() }
    }

    fun connect(context: Context, address: String) {
        disconnect()
        val adapter = bluetoothAdapter(context) ?: run {
            connectionStatus = "No Bluetooth adapter"
            return
        }
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        connectionStatus = "Connecting to $address…"
        connectedAddress = address
        services = emptyList()
        readValues = emptyMap()
        try {
            gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
                // API 37+ (Android 17): every Context-based connectGatt overload is
                // deprecated in favour of the settings-object overload. Direct
                // connect (autoConnect off) over LE, as before; automatic MTU
                // negotiation is off by default in the old overloads but on by
                // default here, so disable it to preserve existing behaviour.
                // Callbacks arrive on the main thread, where the Compose state
                // they mutate is read.
                val settings = BluetoothGattConnectionSettings.Builder()
                    .setTransport(BluetoothDevice.TRANSPORT_LE)
                    .setAutoConnectEnabled(false)
                    .setAutomaticMtuEnabled(false)
                    .build()
                device.connectGatt(
                    settings,
                    context.applicationContext.mainExecutor,
                    gattCallback
                )
            } else {
                // API 26-36 (minSdk 26): the transport+PHY overload is the
                // current API on these versions; it is only marked deprecated
                // from API 37, where the branch above takes over. PHY_LE_1M_MASK
                // preserves the old overload's implicit 1M PHY, which every BLE
                // peripheral supports and is all this scanner needs.
                @Suppress("DEPRECATION")
                val legacyGatt = device.connectGatt(
                    context.applicationContext,
                    false,
                    gattCallback,
                    BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK
                )
                legacyGatt
            }
            if (gatt == null) {
                connectionStatus = "Connection to $address could not be started."
                connectedAddress = null
            }
        } catch (e: SecurityException) {
            connectionStatus = "Missing BLUETOOTH_CONNECT permission: ${e.message}"
            connectedAddress = null
        }
    }

    fun disconnect() {
        val current = gatt
        gatt = null
        if (current != null) {
            try {
                current.disconnect()
            } catch (_: SecurityException) {
            }
            current.close()
        }
        if (connectedAddress != null) {
            connectionStatus = "Disconnected"
        }
        connectedAddress = null
        services = emptyList()
    }

    fun readCharacteristic(serviceUuid: String, characteristicUuid: String) {
        val current = gatt ?: run {
            connectionStatus = "Not connected — connect first, then read."
            return
        }
        val service = current.services.firstOrNull { it.uuid.toString() == serviceUuid }
        val characteristic = service?.characteristics?.firstOrNull { it.uuid.toString() == characteristicUuid }
        if (characteristic == null) {
            connectionStatus = "Characteristic not found (services may have changed). Reconnect and try again."
            return
        }
        try {
            @Suppress("DEPRECATION")
            val started = current.readCharacteristic(characteristic)
            connectionStatus = if (started) "Reading $characteristicUuid…" else "Read could not be started."
        } catch (e: SecurityException) {
            connectionStatus = "Missing BLUETOOTH_CONNECT permission: ${e.message}"
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectionStatus = "Connected. Discovering services…"
                    try {
                        gatt.discoverServices()
                    } catch (_: SecurityException) {
                        connectionStatus = "Connected, but service discovery needs BLUETOOTH_CONNECT permission."
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connectionStatus = if (status == BluetoothGatt.GATT_SUCCESS) {
                        "Disconnected"
                    } else {
                        "Disconnected (status $status)"
                    }
                    connectedAddress = null
                    services = emptyList()
                    gatt.close()
                    if (this@BleState.gatt === gatt) this@BleState.gatt = null
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                connectionStatus = "Service discovery failed (status $status)."
                return
            }
            services = gatt.services.map { service ->
                GattServiceInfo(
                    uuid = service.uuid.toString(),
                    characteristics = service.characteristics.map { characteristic ->
                        GattCharacteristicInfo(
                            serviceUuid = service.uuid.toString(),
                            uuid = characteristic.uuid.toString(),
                            properties = characteristic.properties,
                            propertyNames = propertyNames(characteristic.properties)
                        )
                    }
                )
            }
            connectionStatus = "Connected — ${services.size} service(s) found."
        }

        @Deprecated("Used on Android 12 and below")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            @Suppress("DEPRECATION")
            handleRead(characteristic, characteristic.value, status)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleRead(characteristic, value, status)
        }

        private fun handleRead(
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray?,
            status: Int
        ) {
            val key = "${characteristic.service.uuid}|${characteristic.uuid}"
            if (status != BluetoothGatt.GATT_SUCCESS || value == null) {
                readValues = readValues + (key to "Read failed (status $status)")
                connectionStatus = "Read failed (status $status)."
                return
            }
            val text = value.toUtf8Display()
            readValues = readValues + (key to "Hex: ${value.toHex()}\nUTF-8: $text")
            connectionStatus = "Read ${value.size} byte(s) from ${characteristic.uuid}."
        }
    }

    companion object {
        fun bluetoothAdapter(context: Context): BluetoothAdapter? {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            return manager?.adapter
        }

        fun propertyNames(properties: Int): String {
            val names = mutableListOf<String>()
            if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) names += "READ"
            if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) names += "WRITE"
            if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) names += "WRITE_NO_RESPONSE"
            if (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) names += "NOTIFY"
            if (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) names += "INDICATE"
            if (properties and BluetoothGattCharacteristic.PROPERTY_BROADCAST != 0) names += "BROADCAST"
            if (properties and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0) names += "SIGNED_WRITE"
            if (properties and BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS != 0) names += "EXTENDED"
            return if (names.isEmpty()) "none" else names.joinToString(", ")
        }
    }
}

fun ByteArray.toHex(): String =
    if (isEmpty()) "(empty)" else joinToString(" ") { String.format(Locale.US, "%02X", it) }

fun ByteArray.toUtf8Display(): String {
    if (isEmpty()) return "(empty)"
    val decoded = String(this, Charsets.UTF_8)
    return decoded.map { ch -> if (ch.code in 32..126 || ch == '\n' || ch == '\t') ch else '·' }
        .joinToString("")
}

fun requiredPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

fun hasPermissions(context: Context): Boolean =
    requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BleScannerApp()
                }
            }
        }
    }
}

@Composable
fun BleScannerApp() {
    val context = LocalContext.current
    val state = remember { BleState() }
    var permissionGranted by remember { mutableStateOf(hasPermissions(context)) }
    var bluetoothOn by remember {
        mutableStateOf(BleState.bluetoothAdapter(context)?.isEnabled == true)
    }
    var filter by remember { mutableStateOf("") }
    var selectedAddress by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionGranted = hasPermissions(context)
        bluetoothOn = BleState.bluetoothAdapter(context)?.isEnabled == true
    }

    DisposableEffect(Unit) {
        onDispose {
            state.stopScan(context)
            state.disconnect()
        }
    }

    val selected = selectedAddress?.let { state.devices[it] }
    if (selected != null) {
        DeviceDetailScreen(
            device = selected,
            state = state,
            onBack = {
                state.disconnect()
                selectedAddress = null
            }
        )
        return
    }

    val sorted = state.devices.values.sortedByDescending { it.rssi }
    val visible = if (filter.isBlank()) sorted else sorted.filter { device ->
        val needle = filter.trim().lowercase(Locale.US)
        (device.name?.lowercase(Locale.US)?.contains(needle) == true) ||
            device.address.lowercase(Locale.US).contains(needle) ||
            device.serviceUuids.any { it.lowercase(Locale.US).contains(needle) }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("BLE Scanner", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text(
            "Nearby Bluetooth Low Energy devices, strongest signal first.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))

        if (!permissionGranted) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Bluetooth permission needed", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            "This app needs Nearby devices permission (Bluetooth scan + connect) to find BLE devices and connect to one you tap. Scan results are not used to work out your location."
                        } else {
                            "On Android 11 and below, BLE scanning requires Location permission. This app only uses it to receive scan results; it does not track or store your location."
                        }
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { permissionLauncher.launch(requiredPermissions()) }) {
                        Text("Grant permission")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (!bluetoothOn) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Bluetooth is off", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("Turn Bluetooth on to scan for nearby BLE devices.")
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }) { Text("Open Bluetooth settings") }
                        OutlinedButton(onClick = {
                            bluetoothOn = BleState.bluetoothAdapter(context)?.isEnabled == true
                            permissionGranted = hasPermissions(context)
                        }) { Text("Recheck") }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = permissionGranted,
                onClick = {
                    bluetoothOn = BleState.bluetoothAdapter(context)?.isEnabled == true
                    if (state.scanning) state.stopScan(context) else state.startScan(context)
                }
            ) {
                Text(if (state.scanning) "Stop scan" else "Start scan")
            }
            OutlinedButton(onClick = { state.clearDevices() }) { Text("Clear") }
            Text("${visible.size} device(s)", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        state.scanError?.let { error ->
            Spacer(Modifier.height(8.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
        if (state.scanning) {
            Spacer(Modifier.height(8.dp))
            Text("Scanning…", color = MaterialTheme.colorScheme.primary)
        }

        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            label = { Text("Filter by name, MAC, or service UUID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        if (visible.isEmpty()) {
            Text(
                when {
                    !permissionGranted -> "Grant permission, then tap Start scan."
                    state.scanning -> "Scanning — no matching devices yet. Make sure the device is advertising and nearby."
                    state.devices.isEmpty() -> "No devices yet. Tap Start scan."
                    else -> "No devices match that filter."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(visible, key = { it.address }) { device ->
                DeviceCard(device = device, onClick = { selectedAddress = device.address })
            }
        }
    }
}

@Composable
fun SignalBars(rssi: Int) {
    val filled = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -80 -> 2
        rssi >= -90 -> 1
        else -> 0
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height((6 + i * 4).dp)
                    .background(
                        if (i <= filled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(1.dp)
                    )
            )
        }
    }
}

fun formatTime(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(millis))

@Composable
fun DeviceCard(device: BleDeviceInfo, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        device.name ?: "Unknown",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Text(device.address, fontFamily = FontFamily.Monospace)
                }
                SignalBars(device.rssi)
                Spacer(Modifier.width(8.dp))
                Text("${device.rssi} dBm", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Connectable: ${if (device.connectable) "yes" else "no"}  ·  Last seen ${formatTime(device.lastSeenMillis)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
            if (device.serviceUuids.isNotEmpty()) {
                Text(
                    "Services: ${device.serviceUuids.joinToString(", ")}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            device.manufacturerData?.let {
                Text(
                    "Manufacturer: $it",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun DetailRow(label: String, value: String) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}

@Composable
fun DeviceDetailScreen(device: BleDeviceInfo, state: BleState, onBack: () -> Unit) {
    val context = LocalContext.current
    val isConnectedHere = state.connectedAddress == device.address

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        OutlinedButton(onClick = onBack) { Text("← Back to scan") }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(device.name ?: "Unknown", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(device.address, fontFamily = FontFamily.Monospace)
            }
            SignalBars(device.rssi)
            Spacer(Modifier.width(8.dp))
            Text("${device.rssi} dBm", fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))

        DetailRow("Connectable", if (device.connectable) "yes" else "no")
        DetailRow("Last seen", formatTime(device.lastSeenMillis))
        device.txPower?.let { DetailRow("TX power", "$it dBm") }
        device.advertiseFlags?.let {
            DetailRow("Advertise flags", "0x${String.format(Locale.US, "%02X", it)}")
        }
        DetailRow(
            "Advertised service UUIDs",
            if (device.serviceUuids.isEmpty()) "(none advertised)" else device.serviceUuids.joinToString("\n")
        )
        device.manufacturerData?.let { DetailRow("Manufacturer data", it) }
        device.serviceData?.let { DetailRow("Service data", it) }
        device.rawAdvertisementHex?.let { DetailRow("Raw advertisement", it) }

        Spacer(Modifier.height(16.dp))
        Text("GATT connection", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(state.connectionStatus, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = device.connectable && !isConnectedHere,
                onClick = {
                    state.stopScan(context)
                    state.connect(context, device.address)
                }
            ) { Text("Connect") }
            OutlinedButton(
                enabled = isConnectedHere,
                onClick = { state.disconnect() }
            ) { Text("Disconnect") }
        }
        if (!device.connectable) {
            Spacer(Modifier.height(6.dp))
            Text(
                "This device advertises as non-connectable, so GATT connection is disabled.",
                color = MaterialTheme.colorScheme.error
            )
        }

        if (state.services.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("Services & characteristics", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            state.services.forEach { service ->
                Spacer(Modifier.height(10.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Service", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(service.uuid, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                        if (service.characteristics.isEmpty()) {
                            Text("(no characteristics)", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        service.characteristics.forEach { characteristic ->
                            Spacer(Modifier.height(10.dp))
                            Text("Characteristic", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(characteristic.uuid, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            Text(
                                "Properties: ${characteristic.propertyNames}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp
                            )
                            val key = "${characteristic.serviceUuid}|${characteristic.uuid}"
                            state.readValues[key]?.let { value ->
                                Spacer(Modifier.height(4.dp))
                                Text(value, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            }
                            if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(onClick = {
                                    state.readCharacteristic(characteristic.serviceUuid, characteristic.uuid)
                                }) { Text("Read value") }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

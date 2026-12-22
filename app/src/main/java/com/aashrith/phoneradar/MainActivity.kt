package com.aashrith.phoneradar

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.security.SecureRandom
import java.util.Locale

private val AppBackground = Color(0xFFF4F7F5)
private val Ink = Color(0xFF14251D)
private val Green = Color(0xFF16834A)
private val Muted = Color(0xFF68776F)
private val CardWhite = Color.White

class MainActivity : ComponentActivity() {
    private var permissionResult: ((Boolean) -> Unit)? = null
    private var requestedPermissions: Array<String> = emptyArray()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val locationGranted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            // The composable checks the exact Bluetooth permissions needed for the selected role.
            permissionResult?.invoke(locationGranted)
            permissionResult = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PhoneRadarTheme {
                RadarHome(onRequestPermissions = { callback -> requestPhoneRadarPermissions(callback) })
            }
        }
    }

    private fun requestPhoneRadarPermissions(onComplete: (Boolean) -> Unit) {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions += Manifest.permission.BLUETOOTH_SCAN
            permissions += Manifest.permission.BLUETOOTH_CONNECT
            permissions += Manifest.permission.BLUETOOTH_ADVERTISE
        }
        requestedPermissions = permissions.distinct().toTypedArray()
        val missing = requestedPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
        if (missing.isEmpty()) {
            onComplete(true)
        } else {
            permissionResult = onComplete
            permissionLauncher.launch(missing)
        }
    }
}

@Composable
private fun PhoneRadarTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Green,
            onPrimary = Color.White,
            background = AppBackground,
            surface = CardWhite,
            onSurface = Ink
        ),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadarHome(onRequestPermissions: ((Boolean) -> Unit) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val gps = remember { GpsRepository(context) }
    val ble = remember { PhoneRadarBleTransport(context) }

    var mode by remember { mutableStateOf("RADAR") }
    var localLocation by remember { mutableStateOf<PhoneLocation?>(null) }
    var gpsRunning by remember { mutableStateOf(false) }
    var gpsStatus by remember { mutableStateOf("GPS is stopped") }
    var targetStatus by remember { mutableStateOf("Sharing is off") }
    var radarStatus by remember { mutableStateOf("Not connected") }
    var targetSharing by remember { mutableStateOf(false) }
    var targetPin by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var selectedPhone by remember { mutableStateOf<PhoneRadarBleTransport.NearbyPhone?>(null) }
    var pairingCode by remember { mutableStateOf("") }
    var remoteLocation by remember { mutableStateOf<SharedLocationPacket?>(null) }
    val nearbyPhones: SnapshotStateList<PhoneRadarBleTransport.NearbyPhone> = remember { mutableStateListOf() }

    DisposableEffect(Unit) {
        onDispose { ble.stopAll() }
    }

    LaunchedEffect(gpsRunning, mode, targetSharing) {
        if (!gpsRunning) return@LaunchedEffect
        if (!gps.hasPermission()) {
            gpsStatus = "Location permission is required"
            gpsRunning = false
            return@LaunchedEffect
        }
        gpsStatus = "Waiting for a GPS fix…"
        try {
            gps.locations().collect { update ->
                localLocation = update
                gpsStatus = "GPS updated · ±${update.accuracyMeters.toInt()} m"
                if (mode == "TARGET" && targetSharing) ble.updateSharedLocation(update)
            }
        } catch (error: Exception) {
            gpsStatus = error.message ?: "Unable to read GPS"
        }
    }

    LaunchedEffect(scanning) {
        if (scanning) {
            delay(20_000)
            if (scanning) {
                ble.stopScan()
                scanning = false
                radarStatus = if (nearbyPhones.isEmpty()) {
                    "No PhoneRadar target found. Keep both phones close and scan again."
                } else {
                    "Scan complete · select a target below"
                }
            }
        }
    }

    fun permissionsGrantedForCurrentMode(): Boolean {
        val locationOkay = gps.hasPermission()
        if (!locationOkay) return false
        return if (mode == "TARGET") ble.hasTargetPermissions() else ble.hasRadarPermissions()
    }

    fun requestAndRun(action: () -> Unit) {
        if (permissionsGrantedForCurrentMode()) {
            action()
        } else {
            onRequestPermissions { granted ->
                if (granted && permissionsGrantedForCurrentMode()) action()
                else if (mode == "TARGET") targetStatus = "Required permissions were not granted"
                else radarStatus = "Required permissions were not granted"
            }
        }
    }

    fun stopCurrentMode() {
        ble.stopScan()
        ble.stopSharing()
        ble.stopAll()
        gpsRunning = false
        targetSharing = false
        targetPin = null
        scanning = false
        selectedPhone = null
        pairingCode = ""
        remoteLocation = null
    }

    Scaffold(
        containerColor = AppBackground,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PhoneRadar", fontWeight = FontWeight.Bold, color = Ink)
                        Text(
                            "CONSENT-BASED · PHONE-TO-PHONE GPS",
                            fontSize = 10.sp,
                            color = Muted,
                            letterSpacing = 1.sp
                        )
                    }
                },
                actions = {
                    Icon(Icons.Default.Bluetooth, contentDescription = null, tint = Green, modifier = Modifier.padding(end = 16.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppBackground)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFE6EEE9), RoundedCornerShape(16.dp))
                    .padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf("RADAR", "TARGET").forEach { item ->
                    Button(
                        onClick = {
                            if (mode != item) {
                                stopCurrentMode()
                                mode = item
                                radarStatus = "Not connected"
                                targetStatus = "Sharing is off"
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (mode == item) Green else Color.Transparent,
                            contentColor = if (mode == item) Color.White else Ink
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp)
                    ) { Text(item, fontWeight = FontWeight.Bold) }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = Color(0xFFDDF3E5)) {
                    Icon(Icons.Default.GpsFixed, null, tint = Green, modifier = Modifier.padding(10.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("$mode MODE", fontWeight = FontWeight.Bold, color = Ink)
                    Text(
                        if (mode == "RADAR") "Find and connect to an authorized target phone"
                        else "Choose when this phone shares its live location",
                        color = Muted,
                        fontSize = 12.sp
                    )
                }
                AssistChip(onClick = {}, label = { Text("BLE DIRECT") })
            }

            if (mode == "TARGET") {
                TargetPanel(
                    sharing = targetSharing,
                    pin = targetPin,
                    status = targetStatus,
                    gpsStatus = gpsStatus,
                    onStart = {
                        requestAndRun {
                            if (!ble.hasBluetoothEnabled()) {
                                targetStatus = "Turn on Bluetooth, then try again"
                            } else {
                                val code = String.format(Locale.US, "%06d", SecureRandom().nextInt(1_000_000))
                                targetPin = code
                                targetSharing = true
                                gpsRunning = true
                                ble.startSharing(code) { targetStatus = it }
                            }
                        }
                    },
                    onStop = {
                        ble.stopSharing()
                        targetSharing = false
                        targetPin = null
                        gpsRunning = false
                        targetStatus = "Sharing stopped"
                    }
                )
                Text(
                    "The six-digit code is temporary. Give it only to the person you want to share with. Location is sent only after that code is accepted.",
                    color = Muted,
                    fontSize = 12.sp
                )
            } else {
                RadarPanel(
                    status = radarStatus,
                    phones = nearbyPhones,
                    selectedPhone = selectedPhone,
                    pairingCode = pairingCode,
                    onPairingCodeChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                    onScan = {
                        requestAndRun {
                            if (!ble.hasBluetoothEnabled()) {
                                radarStatus = "Turn on Bluetooth, then try again"
                            } else {
                                gpsRunning = true
                                nearbyPhones.clear()
                                selectedPhone = null
                                remoteLocation = null
                                scanning = true
                                ble.startScan(
                                    onDevice = { phone ->
                                        val index = nearbyPhones.indexOfFirst { it.address == phone.address }
                                        if (index >= 0) nearbyPhones[index] = phone else nearbyPhones.add(phone)
                                    },
                                    onStatus = { radarStatus = it }
                                )
                            }
                        }
                    },
                    onStopScan = {
                        ble.stopScan()
                        scanning = false
                        radarStatus = "Scan stopped"
                    },
                    onSelect = {
                        selectedPhone = it
                        pairingCode = ""
                    },
                    onConnect = {
                        val selected = selectedPhone
                        if (selected == null) {
                            radarStatus = "Select a target phone first"
                        } else {
                            requestAndRun {
                                ble.stopScan()
                                scanning = false
                                ble.connect(
                                    selected.address,
                                    pairingCode,
                                    onStatus = { radarStatus = it },
                                    onLocation = { remoteLocation = it }
                                )
                            }
                        }
                    },
                    onDisconnect = {
                        ble.stopAll()
                        remoteLocation = null
                        selectedPhone = null
                        radarStatus = "Disconnected"
                    },
                    scanning = scanning
                )

                val calculated = remember(localLocation, remoteLocation) {
                    val local = localLocation
                    val remote = remoteLocation
                    if (local != null && remote != null) {
                        LocationMath.distanceMeters(local.latitude, local.longitude, remote.latitude, remote.longitude) to
                            LocationMath.bearingDegrees(local.latitude, local.longitude, remote.latitude, remote.longitude)
                    } else null
                }
                RadarGraphic(
                    distanceMeters = calculated?.first,
                    bearingDegrees = calculated?.second,
                    modifier = Modifier.fillMaxWidth().height(220.dp)
                )
                Card(colors = CardDefaults.cardColors(containerColor = CardWhite), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("REMOTE TARGET", fontWeight = FontWeight.Bold, color = Ink)
                        if (remoteLocation == null) {
                            Text("No remote location yet", color = Muted, fontSize = 13.sp)
                        } else {
                            val packet = remoteLocation!!
                            DataRow("Device", packet.deviceName)
                            DataRow("Distance", calculated?.first?.let(::formatDistance) ?: "Waiting for your GPS")
                            DataRow("Direction", calculated?.second?.let { "${LocationMath.cardinal(it)} · ${it.toInt()}°" } ?: "—")
                            DataRow("Latitude", String.format(Locale.US, "%.6f°", packet.latitude))
                            DataRow("Longitude", String.format(Locale.US, "%.6f°", packet.longitude))
                            DataRow("GPS accuracy", "±${packet.accuracyMeters.toInt()} m")
                            val ageSeconds = ((System.currentTimeMillis() - packet.timestampMillis).coerceAtLeast(0L)) / 1000
                            Text(
                                if (ageSeconds <= 8) "LIVE · updated ${ageSeconds}s ago" else "STALE · last update ${ageSeconds}s ago",
                                color = if (ageSeconds <= 8) Green else Color(0xFFB56A14),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = CardWhite), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("THIS PHONE · GPS", fontWeight = FontWeight.Bold, color = Ink)
                    DataRow("Latitude", localLocation?.let { String.format(Locale.US, "%.6f°", it.latitude) } ?: "—")
                    DataRow("Longitude", localLocation?.let { String.format(Locale.US, "%.6f°", it.longitude) } ?: "—")
                    DataRow("Accuracy", localLocation?.let { "±${it.accuracyMeters.toInt()} m" } ?: "—")
                    Text(gpsStatus, color = if (localLocation != null) Green else Muted, fontSize = 12.sp)
                    if (mode == "RADAR") {
                        OutlinedButton(
                            onClick = {
                                if (gpsRunning) {
                                    gpsRunning = false
                                    gpsStatus = "GPS stopped"
                                } else {
                                    requestAndRun { gpsRunning = true }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.MyLocation, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (gpsRunning) "Stop this phone's GPS" else "Start this phone's GPS")
                        }
                    } else {
                        Text("Target mode starts GPS automatically while sharing is active.", color = Muted, fontSize = 11.sp)
                    }
                }
            }

            Text(
                "Important: PhoneRadar uses direct Bluetooth LE. Keep both phones nearby, Bluetooth on, and the app open during a session. GPS and Bluetooth range/accuracy depend on the phones and surroundings.",
                color = Muted,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun TargetPanel(
    sharing: Boolean,
    pin: String?,
    status: String,
    gpsStatus: String,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = CardWhite), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("LOCATION SHARING", fontWeight = FontWeight.Bold, color = Ink)
            Text(status, color = if (sharing) Green else Muted, fontSize = 13.sp)
            if (sharing && pin != null) {
                Text("YOUR TEMPORARY CODE", color = Muted, fontSize = 11.sp, letterSpacing = 1.sp)
                Text(pin, color = Green, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
                Text("Enter this code on the Radar phone to authorize location updates.", color = Muted, fontSize = 12.sp)
                Text(gpsStatus, color = Muted, fontSize = 12.sp)
                Button(onClick = onStop, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB33B32))) {
                    Text("Stop sharing now")
                }
            } else {
                Text("Your location is not being sent. Starting a session displays a new code and waits for the other phone to enter it.", color = Muted, fontSize = 13.sp)
                Button(onClick = onStart, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                    Text("Start sharing my location")
                }
            }
        }
    }
}

@Composable
private fun RadarPanel(
    status: String,
    phones: List<PhoneRadarBleTransport.NearbyPhone>,
    selectedPhone: PhoneRadarBleTransport.NearbyPhone?,
    pairingCode: String,
    onPairingCodeChange: (String) -> Unit,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onSelect: (PhoneRadarBleTransport.NearbyPhone) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    scanning: Boolean
) {
    Card(colors = CardDefaults.cardColors(containerColor = CardWhite), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("FIND A TARGET PHONE", fontWeight = FontWeight.Bold, color = Ink)
            Text(status, color = Muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onScan, modifier = Modifier.weight(1f), enabled = !scanning, colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                    Text("Scan nearby")
                }
                OutlinedButton(onClick = onStopScan, enabled = scanning, modifier = Modifier.weight(1f)) {
                    Text("Stop scan")
                }
            }
            if (phones.isNotEmpty()) {
                Text("NEARBY PHONERADAR PHONES", color = Muted, fontSize = 11.sp, letterSpacing = .8.sp)
                phones.forEach { phone ->
                    Card(
                        onClick = { onSelect(phone) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (selectedPhone?.address == phone.address) Color(0xFFE2F2E7) else Color(0xFFF5F7F5)
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Bluetooth, null, tint = Green)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(phone.name, color = Ink, fontWeight = FontWeight.SemiBold)
                                Text("Signal ${phone.rssi} dBm · ${phone.address.takeLast(5)}", color = Muted, fontSize = 11.sp)
                            }
                            if (selectedPhone?.address == phone.address) Text("SELECTED", color = Green, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (selectedPhone != null) {
                Divider(color = Color(0xFFE5EBE7))
                Text("AUTHORIZE ${selectedPhone.name.uppercase(Locale.getDefault())}", color = Ink, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = onPairingCodeChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Six-digit code from Target phone") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { Text("The Target phone owner must share this code with you.") }
                )
                Button(onClick = onConnect, enabled = pairingCode.length == 6, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                    Text("Connect and receive location")
                }
                OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                    Text("Disconnect")
                }
            }
        }
    }
}

@Composable
private fun DataRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, fontSize = 12.sp)
        Text(value, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
    }
}

@Composable
private fun RadarGraphic(
    distanceMeters: Double?,
    bearingDegrees: Double?,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = Color(0xFF153D2B)),
        shape = RoundedCornerShape(22.dp)
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(12.dp)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = size.minDimension * .43f
                for (fraction in listOf(1f, .72f, .44f, .16f)) {
                    drawCircle(
                        color = Color(0xFF4D8B69),
                        radius = radius * fraction,
                        center = center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
                    )
                }
                drawLine(Color(0xFF4D8B69), Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), 1.dp.toPx())
                drawLine(Color(0xFF4D8B69), Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), 1.dp.toPx())
                drawCircle(Color(0xFFB9F6CA), radius = 3.dp.toPx(), center = center)
                if (distanceMeters != null && bearingDegrees != null) {
                    val normalizedDistance = (distanceMeters / 100.0).coerceIn(0.12, 1.0).toFloat()
                    val radians = Math.toRadians(bearingDegrees)
                    val target = Offset(
                        x = center.x + (kotlin.math.sin(radians) * radius * normalizedDistance).toFloat(),
                        y = center.y - (kotlin.math.cos(radians) * radius * normalizedDistance).toFloat()
                    )
                    drawLine(Color(0xFFB9F6CA), center, target, strokeWidth = 2.dp.toPx())
                    drawCircle(Color(0xFFFFD166), radius = 7.dp.toPx(), center = target)
                    drawCircle(Color.White, radius = 2.dp.toPx(), center = target)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("N", color = Color(0xFFB9F6CA), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(135.dp))
                Text(
                    when {
                        distanceMeters == null -> "WAITING FOR TARGET"
                        distanceMeters > 100 -> "TARGET OUTSIDE 100 M SCALE"
                        else -> "TARGET LOCATED"
                    },
                    color = Color(0xFFB9F6CA),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

private fun formatDistance(meters: Double): String =
    if (meters >= 1000.0) String.format(Locale.US, "%.2f km", meters / 1000.0)
    else String.format(Locale.US, "%.1f m", meters)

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.util.Locale

private val Navy = Color(0xFFF4F7F5)
private val Ink = Color(0xFF14251D)
private val Green = Color(0xFF16834A)
private val Muted = Color(0xFF68776F)
private val CardWhite = Color.White

class MainActivity : ComponentActivity() {
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PhoneRadarTheme {
                RadarHome(
                    onRequestLocation = { requestLocationPermissions() },
                    onRequestNearby = { requestNearbyPermissions() }
                )
            }
        }
    }

    private fun requestLocationPermissions() {
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun requestNearbyPermissions() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions += Manifest.permission.BLUETOOTH_SCAN
            permissions += Manifest.permission.BLUETOOTH_CONNECT
            permissions += Manifest.permission.BLUETOOTH_ADVERTISE
        }
        if (Build.VERSION.SDK_INT >= 33) {
            permissions += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        if (permissions.isNotEmpty()) permissionLauncher.launch(permissions.toTypedArray())
    }
}

@Composable
private fun PhoneRadarTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Green,
            onPrimary = Color.White,
            background = Navy,
            surface = CardWhite,
            onSurface = Ink
        ),
        content = content
    )
}

@Composable
private fun RadarHome(
    onRequestLocation: () -> Unit,
    onRequestNearby: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val gps = remember { GpsRepository(context) }
    val ble = remember { BleScanner(context) }
    val wifi = remember { WifiDirectManager(context) }
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf("RADAR") }
    var location by remember { mutableStateOf<PhoneLocation?>(null) }
    var gpsRunning by remember { mutableStateOf(false) }
    var gpsStatus by remember { mutableStateOf("Waiting for GPS") }
    var bleStatus by remember { mutableStateOf("Not connected") }
    var wifiStatus by remember { mutableStateOf("Not started") }
    var bleDevices by remember { mutableStateOf(0) }

    LaunchedEffect(gpsRunning) {
        if (gpsRunning) {
            if (!gps.hasPermission()) {
                gpsStatus = "Grant location permission first"
                gpsRunning = false
            } else {
                gpsStatus = "Searching for location…"
                try {
                    gps.locations().collect {
                        location = it
                        gpsStatus = "Location updated"
                    }
                } catch (e: Exception) {
                    gpsStatus = e.message ?: "GPS error"
                }
            }
        }
    }

    Scaffold(
        containerColor = Navy,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PhoneRadar", fontWeight = FontWeight.Bold, color = Ink)
                        Text("DIRECT PHONE LOCATION", fontSize = 10.sp, color = Muted, letterSpacing = 1.2.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().background(Color(0xFFE6EEE9), RoundedCornerShape(16.dp)).padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf("RADAR", "TARGET").forEach { item ->
                    Button(
                        onClick = { mode = item },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (mode == item) Green else Color.Transparent,
                            contentColor = if (mode == item) Color.White else Ink
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp)
                    ) { Text(item) }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = Color(0xFFDDF3E5)) {
                    Icon(Icons.Default.GpsFixed, null, tint = Green, modifier = Modifier.padding(9.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("$mode MODE", fontWeight = FontWeight.Bold, color = Ink)
                    Text(if (mode == "RADAR") "Receive an authorized phone's location" else "Share this phone's location", color = Muted, fontSize = 12.sp)
                }
                AssistChip(onClick = {}, label = { Text("LOCAL ONLY") })
            }

            RadarGraphic(
                hasFix = location != null,
                modifier = Modifier.fillMaxWidth().height(205.dp)
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = CardWhite),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("MY GPS LOCATION", fontWeight = FontWeight.Bold, color = Ink)
                    DataRow("Latitude", location?.latitude?.let { String.format(Locale.US, "%.6f°", it) } ?: "—")
                    DataRow("Longitude", location?.longitude?.let { String.format(Locale.US, "%.6f°", it) } ?: "—")
                    DataRow("Accuracy", location?.let { "±${it.accuracyMeters.toInt()} m" } ?: "—")
                    DataRow("Altitude", location?.altitudeMeters?.let { "${it.toInt()} m" } ?: "—")
                    Text(gpsStatus, color = if (location != null) Green else Muted, fontSize = 12.sp)
                    Button(
                        onClick = {
                            if (gpsRunning) gpsRunning = false
                            else {
                                if (!gps.hasPermission()) onRequestLocation()
                                else gpsRunning = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Green)
                    ) {
                        Icon(Icons.Default.MyLocation, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (gpsRunning) "Stop GPS" else "Start GPS")
                    }
                }
            }

            Text("CONNECTION OPTIONS", fontWeight = FontWeight.Bold, color = Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectionCard(
                    title = "Bluetooth LE",
                    subtitle = bleStatus,
                    icon = { Icon(Icons.Default.Bluetooth, null, tint = Green) },
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onRequestNearby()
                        bleStatus = if (ble.isAvailable()) "Bluetooth ready" else "Enable Bluetooth"
                    }
                )
                ConnectionCard(
                    title = "Wi-Fi Direct",
                    subtitle = wifiStatus,
                    icon = { Icon(Icons.Default.Wifi, null, tint = Green) },
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onRequestNearby()
                        wifi.discover(
                            onStarted = { wifiStatus = "Peer discovery started" },
                            onError = { wifiStatus = it }
                        )
                    }
                )
            }
            Text(
                "Privacy: location sharing is user-controlled. GPS coordinates are not transmitted in this starter build.",
                color = Muted, fontSize = 11.sp
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DataRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Muted, fontSize = 13.sp)
        Text(value, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

@Composable
private fun ConnectionCard(
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier,
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = CardWhite),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            icon()
            Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(subtitle, color = Muted, fontSize = 11.sp, maxLines = 2)
        }
    }
}

@Composable
private fun RadarGraphic(hasFix: Boolean, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = Color(0xFF153D2B)),
        shape = RoundedCornerShape(22.dp)
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(12.dp)) {
                val center = Offset(size.width / 2, size.height / 2)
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
                drawCircle(Green, radius = 6.dp.toPx(), center = center)
                if (hasFix) {
                    drawCircle(Color(0xFFB9F6CA), radius = 3.dp.toPx(), center = center)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("N", color = Color(0xFFB9F6CA), fontSize = 11.sp)
                Spacer(Modifier.height(135.dp))
                Text(if (hasFix) "GPS FIX ACQUIRED" else "WAITING FOR GPS", color = Color(0xFFB9F6CA), fontSize = 10.sp)
            }
        }
    }
}

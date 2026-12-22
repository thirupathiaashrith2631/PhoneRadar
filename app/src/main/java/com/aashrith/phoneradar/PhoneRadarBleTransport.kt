package com.aashrith.phoneradar

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * PhoneRadar's BLE transport.
 *
 * The Target phone is the GATT server/peripheral. The Radar phone is the GATT
 * client/central. Location notifications are sent only after the target owner
 * starts a sharing session and the client submits the session's six-digit code.
 */
class PhoneRadarBleTransport(private val context: Context) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("a7d2f100-9b6c-4f11-a8e4-12c4f06a1000")
        val LOCATION_UUID: UUID = UUID.fromString("a7d2f101-9b6c-4f11-a8e4-12c4f06a1000")
        val AUTH_UUID: UUID = UUID.fromString("a7d2f102-9b6c-4f11-a8e4-12c4f06a1000")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    data class NearbyPhone(val name: String, val address: String, val rssi: Int)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter
    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var serverLocationCharacteristic: BluetoothGattCharacteristic? = null
    private var activePin: String? = null
    private var latestLocationBytes: ByteArray? = null
    private val authorizedDevices = ConcurrentHashMap.newKeySet<String>()
    private val subscribedDevices = ConcurrentHashMap.newKeySet<String>()
    private var targetStatus: ((String) -> Unit)? = null

    private var scanCallback: ScanCallback? = null
    private var clientGatt: BluetoothGatt? = null
    private var radarStatus: ((String) -> Unit)? = null
    private var remoteLocation: ((SharedLocationPacket) -> Unit)? = null

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun hasBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    private fun hasLocationPermission(): Boolean = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        // Android 11 and older require fine location for BLE scanning.
        hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    } else {
        hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    fun hasRadarPermissions(): Boolean = hasLocationPermission() &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (hasPermission(Manifest.permission.BLUETOOTH_SCAN) && hasPermission(Manifest.permission.BLUETOOTH_CONNECT)))

    fun hasTargetPermissions(): Boolean = hasLocationPermission() &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE) && hasPermission(Manifest.permission.BLUETOOTH_CONNECT)))

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun startSharing(pin: String, onStatus: (String) -> Unit) {
        stopSharing()
        targetStatus = onStatus
        activePin = pin

        if (!hasTargetPermissions()) {
            onMain { onStatus("Grant location and nearby-device permissions first") }
            return
        }
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            onMain { onStatus("Turn on Bluetooth on this phone") }
            return
        }
        val bleAdvertiser = btAdapter.bluetoothLeAdvertiser
        if (bleAdvertiser == null) {
            onMain { onStatus("This phone does not support BLE advertising") }
            return
        }

        val locationCharacteristic = BluetoothGattCharacteristic(
            LOCATION_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        locationCharacteristic.addDescriptor(
            BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        val authCharacteristic = BluetoothGattCharacteristic(
            AUTH_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(locationCharacteristic)
            addCharacteristic(authCharacteristic)
        }
        serverLocationCharacteristic = locationCharacteristic

        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) {
                onGattServiceAdded(status, service.uuid)
            }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                val address = device.address
                if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    authorizedDevices.remove(address)
                    subscribedDevices.remove(address)
                    onMain { targetStatus?.invoke("A Radar phone disconnected") }
                } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                    onMain { targetStatus?.invoke("Phone connected; waiting for code") }
                }
            }

            override fun onCharacteristicReadRequest(
                device: BluetoothDevice,
                requestId: Int,
                offset: Int,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (characteristic.uuid != LOCATION_UUID) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, 0, null)
                    return
                }
                if (!authorizedDevices.contains(device.address)) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION, 0, null)
                    return
                }
                val packet = latestLocationBytes
                if (packet == null || offset < 0 || offset > packet.size) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, 0, null)
                    return
                }
                gattServer?.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_SUCCESS,
                    offset,
                    packet.copyOfRange(offset, packet.size)
                )
            }

            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray
            ) {
                if (characteristic.uuid != AUTH_UUID || offset != 0 || preparedWrite) {
                    if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
                    return
                }
                val supplied = String(value, StandardCharsets.UTF_8).trim()
                val accepted = activePin != null && supplied == activePin
                if (responseNeeded) {
                    gattServer?.sendResponse(
                        device,
                        requestId,
                        if (accepted) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE,
                        0,
                        null
                    )
                }
                if (accepted) {
                    authorizedDevices.add(device.address)
                    val name = try { device.name ?: "Radar phone" } catch (_: SecurityException) { "Radar phone" }
                    onMain { targetStatus?.invoke("Sharing with $name") }
                    notifyLocation(device)
                } else {
                    onMain { targetStatus?.invoke("A phone entered an incorrect sharing code") }
                }
            }

            override fun onDescriptorWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray
            ) {
                if (descriptor.uuid != CCCD_UUID || offset != 0 || preparedWrite) {
                    if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
                    return
                }
                val enabled = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                if (enabled) subscribedDevices.add(device.address) else subscribedDevices.remove(device.address)
                if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (enabled && authorizedDevices.contains(device.address)) notifyLocation(device)
            }
        }

        gattServer = bluetoothManager.openGattServer(context, callback)
        if (gattServer == null) {
            onMain { onStatus("Could not open the Bluetooth GATT server") }
            return
        }

        val advCallback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                onMain { onStatus("Sharing is ON — waiting for an authorized Radar phone") }
            }

            override fun onStartFailure(errorCode: Int) {
                onMain {
                    onStatus("BLE advertising failed (code $errorCode). Keep the app open and check Bluetooth.")
                }
            }
        }
        advertiseCallback = advCallback
        advertiser = bleAdvertiser

        // Advertising starts only after Android confirms that the GATT service was added.
        pendingAdvertise = { startAdvertising(bleAdvertiser, advCallback, onStatus) }
        val addResult = gattServer?.addService(service) ?: false
        if (!addResult) {
            pendingAdvertise = null
            onMain { onStatus("Could not register the PhoneRadar BLE service") }
            return
        }
    }

    private var pendingAdvertise: (() -> Unit)? = null

    @SuppressLint("MissingPermission")
    private fun startAdvertising(bleAdvertiser: BluetoothLeAdvertiser, callback: AdvertiseCallback, onStatus: (String) -> Unit) {
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        try {
            bleAdvertiser.startAdvertising(settings, data, callback)
        } catch (e: Exception) {
            onMain { onStatus(e.message ?: "Could not start BLE advertising") }
        }
    }

    /** Called by the GPS flow while Target sharing is active. */
    fun updateSharedLocation(location: PhoneLocation) {
        val deviceName = (Build.MODEL ?: "Phone").replace(',', ' ').replace('|', ' ').take(24)
        val payload = "$deviceName,${location.latitude},${location.longitude},${location.accuracyMeters},${location.timestampMillis}"
        latestLocationBytes = payload.toByteArray(StandardCharsets.UTF_8)
        val server = gattServer ?: return
        val characteristic = serverLocationCharacteristic ?: return
        subscribedDevices.toList().forEach { address ->
            if (!authorizedDevices.contains(address)) return@forEach
            val device = try { adapter?.getRemoteDevice(address) } catch (_: Exception) { null } ?: return@forEach
            notifyLocation(device, server, characteristic)
        }
    }

    @SuppressLint("MissingPermission")
    private fun notifyLocation(
        device: BluetoothDevice,
        server: BluetoothGattServer? = gattServer,
        characteristic: BluetoothGattCharacteristic? = serverLocationCharacteristic
    ) {
        if (!authorizedDevices.contains(device.address) || !subscribedDevices.contains(device.address)) return
        val payload = latestLocationBytes ?: return
        val activeServer = server ?: return
        val activeCharacteristic = characteristic ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val result = activeServer.notifyCharacteristicChanged(device, activeCharacteristic, false, payload)
                if (result != BluetoothStatusCodes.SUCCESS) {
                    onMain { targetStatus?.invoke("Location notification could not be sent (code $result)") }
                }
            } else {
                @Suppress("DEPRECATION")
                run {
                    activeCharacteristic.value = payload
                    if (!activeServer.notifyCharacteristicChanged(device, activeCharacteristic, false)) {
                        onMain { targetStatus?.invoke("Location notification could not be sent") }
                    }
                }
            }
        } catch (_: Exception) {
            onMain { targetStatus?.invoke("Unable to send a location update") }
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(onDevice: (NearbyPhone) -> Unit, onStatus: (String) -> Unit) {
        stopScan()
        radarStatus = onStatus
        if (!hasRadarPermissions()) {
            onMain { onStatus("Grant location and nearby-device permissions first") }
            return
        }
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            onMain { onStatus("Turn on Bluetooth on this phone") }
            return
        }
        val scanner = btAdapter.bluetoothLeScanner
        if (scanner == null) {
            onMain { onStatus("BLE scanning is unavailable on this phone") }
            return
        }
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                val name = try {
                    device.name ?: result.scanRecord?.deviceName ?: "PhoneRadar phone"
                } catch (_: SecurityException) {
                    result.scanRecord?.deviceName ?: "PhoneRadar phone"
                }
                val nearby = NearbyPhone(name, device.address, result.rssi)
                onMain { onDevice(nearby) }
            }

            override fun onScanFailed(errorCode: Int) {
                onMain { onStatus("BLE scan failed (code $errorCode)") }
            }
        }
        scanCallback = callback
        try {
            scanner.startScan(filters, settings, callback)
            onMain { onStatus("Scanning for nearby PhoneRadar targets…") }
        } catch (e: Exception) {
            onMain { onStatus(e.message ?: "Unable to start BLE scan") }
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String, pin: String, onStatus: (String) -> Unit, onLocation: (SharedLocationPacket) -> Unit) {
        stopRadarConnection()
        if (!hasRadarPermissions()) {
            onMain { onStatus("Grant nearby-device permissions first") }
            return
        }
        if (pin.length != 6 || pin.any { !it.isDigit() }) {
            onMain { onStatus("Enter the six-digit code shown on the Target phone") }
            return
        }
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            onMain { onStatus("Turn on Bluetooth on this phone") }
            return
        }
        val device = try { btAdapter.getRemoteDevice(address) } catch (_: IllegalArgumentException) {
            onMain { onStatus("Selected phone is no longer available; scan again") }
            return
        }
        radarStatus = onStatus
        remoteLocation = onLocation
        onMain { onStatus("Connecting to ${device.name ?: "PhoneRadar phone"}…") }
        clientGatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    onMain { radarStatus?.invoke("Bluetooth connection failed (code $status)") }
                    closeClient(gatt)
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    onMain { radarStatus?.invoke("Connected; discovering PhoneRadar service…") }
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    onMain { radarStatus?.invoke("Disconnected from Target phone") }
                    closeClient(gatt)
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    onMain { radarStatus?.invoke("Could not discover the PhoneRadar service") }
                    return
                }
                val service = gatt.getService(SERVICE_UUID)
                val locationCharacteristic = service?.getCharacteristic(LOCATION_UUID)
                val authCharacteristic = service?.getCharacteristic(AUTH_UUID)
                val descriptor = locationCharacteristic?.getDescriptor(CCCD_UUID)
                if (locationCharacteristic == null || authCharacteristic == null || descriptor == null) {
                    onMain { radarStatus?.invoke("This device is not running a compatible PhoneRadar session") }
                    return
                }
                if (!gatt.setCharacteristicNotification(locationCharacteristic, true)) {
                    onMain { radarStatus?.invoke("Could not enable location notifications") }
                    return
                }
                writeNotificationDescriptor(gatt, descriptor)
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (descriptor.uuid != CCCD_UUID) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    onMain { radarStatus?.invoke("Could not subscribe to location updates") }
                    return
                }
                val auth = gatt.getService(SERVICE_UUID)?.getCharacteristic(AUTH_UUID) ?: return
                writeAuthCode(gatt, auth, pin)
            }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                if (characteristic.uuid != AUTH_UUID) return
                onMain {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        radarStatus?.invoke("Code accepted — waiting for GPS updates")
                    } else {
                        radarStatus?.invoke("Code rejected. Check the Target phone's six-digit code.")
                    }
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                if (characteristic.uuid == LOCATION_UUID) handleLocationPacket(value)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                if (characteristic.uuid == LOCATION_UUID) handleLocationPacket(characteristic.value ?: return)
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    private fun writeNotificationDescriptor(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val result = gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (result != BluetoothStatusCodes.SUCCESS) {
                    onMain { radarStatus?.invoke("Could not subscribe to the Target's location") }
                }
            } else {
                @Suppress("DEPRECATION")
                run {
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    if (!gatt.writeDescriptor(descriptor)) onMain { radarStatus?.invoke("Could not subscribe to location") }
                }
            }
        } catch (e: Exception) {
            onMain { radarStatus?.invoke(e.message ?: "Notification setup failed") }
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeAuthCode(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, pin: String) {
        val value = pin.toByteArray(StandardCharsets.UTF_8)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val result = gatt.writeCharacteristic(
                    characteristic,
                    value,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
                if (result != BluetoothStatusCodes.SUCCESS) {
                    onMain { radarStatus?.invoke("Could not send the sharing code") }
                }
            } else {
                @Suppress("DEPRECATION")
                run {
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    characteristic.value = value
                    if (!gatt.writeCharacteristic(characteristic)) onMain { radarStatus?.invoke("Could not send the sharing code") }
                }
            }
        } catch (e: Exception) {
            onMain { radarStatus?.invoke(e.message ?: "Could not send the sharing code") }
        }
    }

    private fun handleLocationPacket(bytes: ByteArray) {
        val parts = String(bytes, StandardCharsets.UTF_8).split(',', limit = 5)
        if (parts.size != 5) return
        val packet = try {
            SharedLocationPacket(
                deviceName = parts[0],
                latitude = parts[1].toDouble(),
                longitude = parts[2].toDouble(),
                accuracyMeters = parts[3].toFloat(),
                timestampMillis = parts[4].toLong()
            )
        } catch (_: NumberFormatException) {
            return
        }
        if (packet.latitude !in -90.0..90.0 || packet.longitude !in -180.0..180.0) return
        onMain {
            remoteLocation?.invoke(packet)
            radarStatus?.invoke("Live location received from ${packet.deviceName}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeClient(gatt: BluetoothGatt) {
        try { gatt.close() } catch (_: Exception) { }
        if (clientGatt === gatt) clientGatt = null
    }

    @SuppressLint("MissingPermission")
    private fun stopRadarConnection() {
        val current = clientGatt
        clientGatt = null
        if (current != null) {
            try { current.disconnect() } catch (_: Exception) { }
            try { current.close() } catch (_: Exception) { }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val callback = scanCallback
        scanCallback = null
        if (callback != null) {
            try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) { }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopSharing() {
        targetStatus = null
        val currentAdvertiser = advertiser
        val currentCallback = advertiseCallback
        if (currentAdvertiser != null && currentCallback != null) {
            try { currentAdvertiser.stopAdvertising(currentCallback) } catch (_: Exception) { }
        }
        advertiser = null
        advertiseCallback = null
        try { gattServer?.clearServices() } catch (_: Exception) { }
        try { gattServer?.close() } catch (_: Exception) { }
        gattServer = null
        serverLocationCharacteristic = null
        activePin = null
        latestLocationBytes = null
        authorizedDevices.clear()
        subscribedDevices.clear()
        pendingAdvertise = null
    }

    fun stopAll() {
        stopScan()
        stopRadarConnection()
        stopSharing()
    }

    /** Invoked by the GATT server once Android confirms service registration. */
    fun onGattServiceAdded(status: Int, serviceUuid: UUID) {
        if (serviceUuid != SERVICE_UUID) return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            onMain { targetStatus?.invoke("PhoneRadar service registration failed") }
            return
        }
        pendingAdvertise?.invoke()
        pendingAdvertise = null
    }
}

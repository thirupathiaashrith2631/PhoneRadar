package com.aashrith.phoneradar

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * BLE discovery foundation. This version discovers nearby BLE devices only.
 * A later protocol step adds the PhoneRadar GATT service, pairing and location transfer.
 */
class BleScanner(private val context: Context) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = manager.adapter

    fun isAvailable(): Boolean = adapter?.isEnabled == true

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(
        onDevice: (String, String, Int) -> Unit,
        onError: (String) -> Unit
    ): ScanCallback? {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null || !hasScanPermission()) {
            onError("Bluetooth unavailable or scan permission missing")
            return null
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                val name = try { device.name ?: "Unnamed device" } catch (_: SecurityException) {
                    "Nearby device"
                }
                onDevice(name, device.address, result.rssi)
            }

            override fun onScanFailed(errorCode: Int) {
                onError("BLE scan failed: $errorCode")
            }
        }

        try {
            scanner.startScan(callback)
        } catch (e: Exception) {
            onError(e.message ?: "Unable to start BLE scan")
            return null
        }
        return callback
    }

    @SuppressLint("MissingPermission")
    fun stopScan(callback: ScanCallback?) {
        if (callback != null && hasScanPermission()) {
            try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) { }
        }
    }
}

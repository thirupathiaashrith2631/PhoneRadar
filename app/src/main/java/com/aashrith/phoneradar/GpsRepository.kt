package com.aashrith.phoneradar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class GpsRepository(private val context: Context) {
    fun hasPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @Suppress("MissingPermission")
    fun locations(): Flow<PhoneLocation> = callbackFlow {
        if (!hasPermission()) {
            close(SecurityException("Location permission not granted"))
            return@callbackFlow
        }

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fineGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(
                    PhoneLocation(
                        latitude = location.latitude,
                        longitude = location.longitude,
                        accuracyMeters = location.accuracy,
                        altitudeMeters = if (location.hasAltitude()) location.altitude else null,
                        speedMetersPerSecond = if (location.hasSpeed()) location.speed else null,
                        bearingDegrees = if (location.hasBearing()) location.bearing else null,
                        timestampMillis = location.time
                    )
                )
            }
        }

        // GPS_PROVIDER requires fine permission. With approximate-only permission,
        // use the network provider rather than failing the entire location flow.
        val providers = if (fineGranted) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        } else {
            listOf(LocationManager.NETWORK_PROVIDER)
        }
        var registered = false
        providers.filter { provider ->
            try { manager.isProviderEnabled(provider) } catch (_: Exception) { false }
        }.forEach { provider ->
            try {
                manager.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
                registered = true
                manager.getLastKnownLocation(provider)?.let(listener::onLocationChanged)
            } catch (_: SecurityException) {
                // Another provider may still be permitted; keep trying it.
            } catch (_: IllegalArgumentException) {
                // Provider unavailable on this phone.
            }
        }

        if (!registered) {
            close(IllegalStateException("No permitted location provider is available. Enable Location Services."))
            return@callbackFlow
        }

        awaitClose { manager.removeUpdates(listener) }
    }
}

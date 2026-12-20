package ir.tipstopnetwork.app

import android.app.AppOpsManager
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * GPS spoofing (جعل GPS) via Android test providers — the only
 * platform-sanctioned mechanism. It works only when the user has
 * selected TipFree as the mock-location app in Developer options
 * and granted location permission; both are checked honestly and
 * reported, never faked. While active, fresh fixes are pushed
 * every second to gps/network/fused test providers so other apps
 * see the chosen coordinates as their current location.
 */
object GpsSpoof {
    private val providers = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        "fused",
    )
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "tipfree-gps-spoof").apply { isDaemon = true }
    }
    @Volatile private var task: ScheduledFuture<*>? = null
    @Volatile var activeLat: Double = 0.0
        private set
    @Volatile var activeLng: Double = 0.0
        private set

    val isActive: Boolean get() = task != null

    /** True when Android will accept test-provider locations from us. */
    fun isMockAppSelected(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
            ?: return false
        return try {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION,
                    Process.myUid(), context.packageName,
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION,
                    Process.myUid(), context.packageName,
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Start spoofing. Returns null on success or an honest reason
     * code: "mock-app-not-selected", "permission", "invalid".
     */
    @Synchronized
    fun start(context: Context, lat: Double, lng: Double): String? {
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 ||
            (lat == 0.0 && lng == 0.0)
        ) return "invalid"
        if (!isMockAppSelected(context)) return "mock-app-not-selected"
        val manager = context.getSystemService(LocationManager::class.java)
            ?: return "unavailable"
        stop(context)
        var registered = 0
        for (provider in providers) {
            try {
                runCatching { manager.removeTestProvider(provider) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    manager.addTestProvider(
                        provider,
                        ProviderProperties.Builder()
                            .setHasAltitudeSupport(true)
                            .setHasSpeedSupport(true)
                            .setHasBearingSupport(true)
                            .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                            .setAccuracy(ProviderProperties.ACCURACY_FINE)
                            .build(),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    manager.addTestProvider(
                        provider, false, false, false, false,
                        true, true, true, 0, 5,
                    )
                }
                manager.setTestProviderEnabled(provider, true)
                registered++
            } catch (_: SecurityException) {
                return "permission"
            } catch (_: Exception) {
                // fused may not accept a test provider on some OEMs;
                // gps+network are enough.
            }
        }
        if (registered == 0) return "permission"
        activeLat = lat
        activeLng = lng
        ExtrasStore.setGps(context, lat, lng)
        pushFix(manager, lat, lng)
        task = scheduler.scheduleAtFixedRate(
            { runCatching { pushFix(manager, lat, lng) } },
            1, 1, TimeUnit.SECONDS,
        )
        return null
    }

    @Synchronized
    fun stop(context: Context) {
        task?.cancel(false)
        task = null
        val manager = context.getSystemService(LocationManager::class.java)
        if (manager != null) {
            for (provider in providers) {
                runCatching { manager.setTestProviderEnabled(provider, false) }
                runCatching { manager.removeTestProvider(provider) }
            }
        }
    }

    private fun pushFix(manager: LocationManager, lat: Double, lng: Double) {
        for (provider in providers) {
            val location = Location(provider).apply {
                latitude = lat
                longitude = lng
                altitude = 0.0
                accuracy = 5f
                bearing = 0f
                speed = 0f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    verticalAccuracyMeters = 5f
                    bearingAccuracyDegrees = 1f
                    speedAccuracyMetersPerSecond = 0.1f
                }
            }
            runCatching { manager.setTestProviderLocation(provider, location) }
        }
    }

    fun status(context: Context): Map<String, Any?> = mapOf(
        "active" to isActive,
        "lat" to if (isActive) activeLat else ExtrasStore.gpsLat(context),
        "lng" to if (isActive) activeLng else ExtrasStore.gpsLng(context),
        "mockAppSelected" to isMockAppSelected(context),
    )
}

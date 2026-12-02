package air.drop.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/** Разрешения, нужные для выбранного режима поиска. Google-сервисы и Bluetooth не нужны. */
fun neededPermissions(mode: Int): List<String> {
    val l = ArrayList<String>()
    if (mode != SearchMode.NETWORK) {
        if (Build.VERSION.SDK_INT <= 32) l += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.NEARBY_WIFI_DEVICES
    }
    if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
    if (Build.VERSION.SDK_INT <= 28) l += Manifest.permission.WRITE_EXTERNAL_STORAGE
    return l
}

fun missingPermissions(ctx: Context, mode: Int): List<String> =
    neededPermissions(mode).filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }

enum class ProblemKind {
    PERMISSIONS, BLUETOOTH_OFF, WIFI_OFF, LOCATION_OFF, NO_LAN, NO_PLAY, NO_BLE, NEARBY_ERROR, NOTIFICATIONS, NO_P2P, PORT_BUSY
}

data class Problem(val kind: ProblemKind, val detail: String? = null)

/** Что мешает работе прямо сейчас (зависит от выбранного режима поиска). */
fun computeProblems(ctx: Context, mode: Int, p2pSupported: Boolean, p2pError: String?, portBusy: Int?): List<Problem> {
    val list = ArrayList<Problem>()
    val near = mode != SearchMode.NETWORK
    val net = mode != SearchMode.NEARBY

    val miss = missingPermissions(ctx, mode)
    if (miss.any { it != Manifest.permission.POST_NOTIFICATIONS }) list += Problem(ProblemKind.PERMISSIONS)
    else if (miss.isNotEmpty()) list += Problem(ProblemKind.NOTIFICATIONS)

    if (near) {
        if (!p2pSupported) {
            list += Problem(ProblemKind.NO_P2P)
        } else {
            try {
                val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
                if (wm != null && !wm.isWifiEnabled) list += Problem(ProblemKind.WIFI_OFF)
            } catch (_: SecurityException) { }
            if (Build.VERSION.SDK_INT <= 32) {
                val lm = ctx.getSystemService(LocationManager::class.java)
                if (lm != null && !LocationManagerCompat.isLocationEnabled(lm)) list += Problem(ProblemKind.LOCATION_OFF)
            }
            if (p2pError != null) list += Problem(ProblemKind.NEARBY_ERROR, p2pError)
        }
    }
    if (net && portBusy != null) list += Problem(ProblemKind.PORT_BUSY, portBusy.toString())
    if (mode == SearchMode.NETWORK) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val lan = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        if (!lan) list += Problem(ProblemKind.NO_LAN)
    }
    return list
}

/** Возможности этого устройства — чтобы сравнивать два телефона, которые не видят друг друга. */
data class Cap(val labelRes: Int, val ok: Boolean?)

fun deviceCaps(ctx: Context): List<Cap> {
    val wifiOn: Boolean? = try {
        ctx.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled
    } catch (_: SecurityException) { null }
    return listOf(
        Cap(R.string.compat_wifi_direct, ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)),
        Cap(R.string.compat_wifi_on, wifiOn),
    )
}

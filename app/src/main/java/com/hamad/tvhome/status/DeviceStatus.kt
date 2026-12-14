package com.hamad.tvhome.status

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * What the Home status row shows. [ssid] is null when not on Wi-Fi, or when Android withholds the
 * network name (it needs the location permission); the row then shows only the Wi-Fi logo.
 */
data class DeviceStatus(val wifi: Boolean, val ssid: String?, val ethernet: Boolean, val bluetooth: Boolean)

object DeviceStatusReader {
    private const val UNKNOWN_SSID = "<unknown ssid>"

    fun read(context: Context): DeviceStatus {
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.activeNetwork?.let(cm::getNetworkCapabilities) }.getOrNull()
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val ethernet = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val bluetooth = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }
            .getOrDefault(false)
        return DeviceStatus(wifi, if (wifi) ssid(app) else null, ethernet && !wifi, bluetooth)
    }

    @Suppress("DEPRECATION")
    private fun ssid(app: Context): String? {
        val raw = runCatching { app.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid }.getOrNull() ?: return null
        val name = raw.removeSurrounding("\"")
        return name.takeUnless { it.isBlank() || it == UNKNOWN_SSID }
    }
}

/** Live Wi-Fi / Ethernet / Bluetooth state; updates only when one of them changes (no polling). */
@Composable
fun rememberDeviceStatus(): State<DeviceStatus> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(DeviceStatusReader.read(context)) }
    DisposableEffect(context) {
        val app = context.applicationContext
        val update = { state.value = DeviceStatusReader.read(app) }
        update()
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update()
            override fun onLost(network: Network) = update()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update()
        }
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = update()
        }
        app.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            },
        )
        // Granting the location permission fires no network event, so re-read when Home resumes.
        val lifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) update()
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            runCatching { cm?.unregisterNetworkCallback(callback) }
            runCatching { app.unregisterReceiver(receiver) }
        }
    }
    return state
}

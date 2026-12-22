package com.example.sensor

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.model.SpatialCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class WifiReading(
    val rssiDbm: Int? = null,
    val signalPercent: Int = 0,
    val band: String = "N/D",
    val linkSpeedMbps: Int = 0,
    val ssid: String = "Sem Wi-Fi",
    val isConnected: Boolean = false,
)

class WifiMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var latestWifiInfo: WifiInfo? = null

    private val _reading = MutableStateFlow(WifiReading())
    val reading: StateFlow<WifiReading> = _reading.asStateFlow()

    fun start() {
        if (pollJob?.isActive == true) return
        registerCallback()
        pollJob = scope.launch {
            while (isActive) {
                _reading.value = readOnce()
                delay(POLL_MS)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        unregisterCallback()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    @SuppressLint("MissingPermission")
    private fun registerCallback() {
        val cm = connectivityManager ?: return
        if (networkCallback != null) return

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    (caps.transportInfo as? WifiInfo)?.let { latestWifiInfo = it }
                }

                override fun onLost(network: Network) {
                    latestWifiInfo = null
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    latestWifiInfo = null
                }
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        runCatching {
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }
    }

    private fun unregisterCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission", "HardwareIds")
    private fun readOnce(): WifiReading {
        val info: WifiInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                latestWifiInfo ?: run {
                    val active = connectivityManager?.activeNetwork
                    val caps = active?.let { connectivityManager.getNetworkCapabilities(it) }
                    caps?.transportInfo as? WifiInfo ?: wifiManager?.connectionInfo
                }
            } else {
                wifiManager?.connectionInfo
            }
        }.getOrNull()

        // Never fabricate RSSI values when Wi-Fi is unavailable or disconnected.
        if (info == null || info.rssi <= -127 || info.networkId == -1) {
            return WifiReading(
                rssiDbm = null,
                signalPercent = 0,
                band = "N/D",
                linkSpeedMbps = 0,
                ssid = "Sem Wi-Fi",
                isConnected = false,
            )
        }

        val rssi = info.rssi.coerceIn(-105, -20)
        val freq = info.frequency.takeIf { it > 0 } ?: 0
        val speed = info.linkSpeed.coerceAtLeast(0)
        val rawSsid = info.ssid?.removePrefix("\"")?.removeSuffix("\"") ?: ""
        val ssid = if (rawSsid.isBlank() || rawSsid.equals("<unknown ssid>", ignoreCase = true)) {
            "Wi-Fi Ativo"
        } else {
            rawSsid
        }

        return WifiReading(
            rssiDbm = rssi,
            signalPercent = SpatialCatalog.rssiToPercent(rssi),
            band = if (freq > 0) toBandLabel(freq) else "N/D",
            linkSpeedMbps = speed,
            ssid = ssid,
            isConnected = true,
        )
    }

    companion object {
        const val POLL_MS = 500L

        fun toBandLabel(freqMhz: Int): String = when {
            freqMhz in 2400..2500 -> "2.4 GHz"
            freqMhz in 5150..5925 -> "5 GHz"
            freqMhz in 5926..7125 -> "6 GHz"
            else -> "${freqMhz} MHz"
        }
    }
}

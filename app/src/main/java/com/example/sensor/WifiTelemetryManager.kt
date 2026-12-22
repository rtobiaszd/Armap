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
import com.example.model.RoomCatalog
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

data class WifiTelemetry(
    val rssiDbm: Int = -65,
    val signalPercent: Int = 50,
    val band: String = "N/D",
    val frequencyMhz: Int = 2437,
    val linkSpeedMbps: Int = 0,
    val ssid: String = "Sem Wi-Fi",
    val isConnected: Boolean = false,
)

class WifiTelemetryManager(context: Context) {

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var latestCallbackWifiInfo: WifiInfo? = null

    private val _telemetry = MutableStateFlow(WifiTelemetry())
    val telemetry: StateFlow<WifiTelemetry> = _telemetry.asStateFlow()

    fun start() {
        if (pollingJob?.isActive == true) return
        registerNetworkCallback()
        pollingJob = scope.launch {
            while (isActive) {
                _telemetry.value = readCurrentTelemetry()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        pollingJob?.cancel()
        pollingJob = null
        unregisterNetworkCallback()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    fun isSignificantDrop(previousRssi: Int, currentRssi: Int): Boolean {
        return (previousRssi - currentRssi) >= SIGNIFICANT_DROP_DBM
    }

    @SuppressLint("MissingPermission")
    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        if (networkCallback != null) return

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    val info = networkCapabilities.transportInfo as? WifiInfo
                    if (info != null) {
                        latestCallbackWifiInfo = info
                    }
                }

                override fun onLost(network: Network) {
                    latestCallbackWifiInfo = null
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    latestCallbackWifiInfo = null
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

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            connectivityManager?.unregisterNetworkCallback(cb)
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission", "HardwareIds")
    private fun readCurrentTelemetry(): WifiTelemetry {
        val wifiInfo: WifiInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                latestCallbackWifiInfo ?: run {
                    val activeNet = connectivityManager?.activeNetwork
                    val caps = activeNet?.let { connectivityManager.getNetworkCapabilities(it) }
                    caps?.transportInfo as? WifiInfo ?: wifiManager?.connectionInfo
                }
            } else {
                wifiManager?.connectionInfo
            }
        }.getOrNull()

        if (wifiInfo == null || wifiInfo.rssi <= -127) {
            return WifiTelemetry(
                rssiDbm = -72,
                signalPercent = RoomCatalog.rssiToPercent(-72),
                band = "N/D",
                frequencyMhz = 2437,
                linkSpeedMbps = 0,
                ssid = "Offline / Sem rede",
                isConnected = false,
            )
        }

        val rssi = wifiInfo.rssi.coerceIn(-105, -20)
        val freq = wifiInfo.frequency.takeIf { it > 0 } ?: 2437
        val speed = wifiInfo.linkSpeed.coerceAtLeast(0)
        val rawSsid = wifiInfo.ssid?.removePrefix("\"")?.removeSuffix("\"") ?: ""
        val cleanSsid = when {
            rawSsid.isBlank() || rawSsid.equals("<unknown ssid>", ignoreCase = true) ->
                "Wi-Fi Ativo"
            else -> rawSsid
        }

        return WifiTelemetry(
            rssiDbm = rssi,
            signalPercent = RoomCatalog.rssiToPercent(rssi),
            band = frequencyToBand(freq),
            frequencyMhz = freq,
            linkSpeedMbps = speed,
            ssid = cleanSsid,
            isConnected = true,
        )
    }

    companion object {
        const val POLL_INTERVAL_MS = 500L
        const val SIGNIFICANT_DROP_DBM = 12

        fun frequencyToBand(frequencyMhz: Int): String = when {
            frequencyMhz in 2400..2500 -> "2.4 GHz"
            frequencyMhz in 5150..5925 -> "5 GHz"
            frequencyMhz in 5926..7125 -> "6 GHz"
            else -> "${frequencyMhz} MHz"
        }
    }
}

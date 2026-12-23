package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.data.model.NetworkInfo
import com.example.data.model.TransportType

class NetworkMonitor(context: Context) {
  private val cm =
    context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

  private var callback: ConnectivityManager.NetworkCallback? = null

  fun currentInfo(): NetworkInfo {
    val active = cm.activeNetwork
    val caps = active?.let { cm.getNetworkCapabilities(it) }
    return buildInfo(active, caps)
  }

  fun start(onChanged: (NetworkInfo) -> Unit) {
    onChanged(currentInfo())
    val cb =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onChanged(currentInfo())
        override fun onLost(network: Network) = onChanged(currentInfo())
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
          onChanged(currentInfo())
        }
      }
    callback = cb
    val req =
      NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
    runCatching { cm.registerNetworkCallback(req, cb) }
  }

  fun stop() {
    callback?.let { cb -> runCatching { cm.unregisterNetworkCallback(cb) } }
    callback = null
  }

  private fun buildInfo(network: Network?, caps: NetworkCapabilities?): NetworkInfo {
    if (network == null || caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
      return NetworkInfo(
        isConnected = false,
        transportLabel = "Offline",
        transportType = TransportType.OFFLINE,
        networkKey = "offline",
      )
    }

    val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    val (type, label) =
      when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> TransportType.WIFI to "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
          TransportType.ETHERNET to "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> TransportType.CELLULAR to "Seluler"
        isVpn -> TransportType.VPN to "VPN"
        else -> TransportType.UNKNOWN to "Jaringan"
      }

    // Track actual active network handle + transport so switching Wi-Fi A -> Wi-Fi B triggers re-detection
    val handle = network.networkHandle.toString()
    val fullLabel = if (isVpn && type != TransportType.VPN) "$label · VPN" else label

    return NetworkInfo(
      isConnected = true,
      transportLabel = fullLabel,
      transportType = type,
      isVpn = isVpn,
      networkKey = "$fullLabel:$handle",
    )
  }
}

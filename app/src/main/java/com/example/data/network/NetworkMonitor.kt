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
    return caps.toNetworkInfo()
  }

  fun start(onChanged: (NetworkInfo) -> Unit) {
    onChanged(currentInfo())
    val cb =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onChanged(currentInfo())
        override fun onLost(network: Network) = onChanged(currentInfo())
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
          onChanged(caps.toNetworkInfo())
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

  private fun NetworkCapabilities?.toNetworkInfo(): NetworkInfo {
    if (this == null || !hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
      return NetworkInfo(
        isConnected = false,
        transportLabel = "Offline",
        transportType = TransportType.OFFLINE,
      )
    }

    val isVpn = hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    val (type, label) =
      when {
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> TransportType.WIFI to "Wi-Fi"
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
          TransportType.ETHERNET to "Ethernet"
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> TransportType.CELLULAR to "Seluler"
        isVpn -> TransportType.VPN to "VPN"
        else -> TransportType.UNKNOWN to "Jaringan"
      }

    return NetworkInfo(
      isConnected = true,
      transportLabel = if (isVpn && type != TransportType.VPN) "$label · VPN" else label,
      transportType = type,
      isVpn = isVpn,
    )
  }
}

package com.inzyhere.universalvideoextractor

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Shared network policy checks for downloads and torrents.
 *
 * Check all available networks instead of only activeNetwork: with a VPN the
 * default route may advertise TRANSPORT_VPN while its validated underlying
 * transport remains Wi-Fi. Work scheduling still asks Android for a Wi-Fi
 * NetworkRequest; this helper makes the runtime guard and UI agree with it.
 */
internal object MobsterNetworkPolicy {
    fun hasValidatedWifi(context: Context): Boolean {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        return connectivity.allNetworks.any { network ->
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@any false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }
}

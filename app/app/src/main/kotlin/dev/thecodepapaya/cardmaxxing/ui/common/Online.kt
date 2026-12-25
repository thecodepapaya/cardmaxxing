package dev.thecodepapaya.cardmaxxing.ui.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * Whether the phone has an internet connection now, so a screen never tells someone who is connected to connect
 * (ui-design.md "Voice and wording"). Provided once by `AppUi`; false where nobody does (previews, screenshots).
 */
val LocalOnline = staticCompositionLocalOf { false }

/** False only when the phone says there is no internet connection; true when it cannot tell. */
fun Context.isOnline(): Boolean = runCatching {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}.getOrDefault(true)

/** [isOnline], followed while the caller is on screen. */
@Composable
fun rememberOnline(): State<Boolean> {
    val context = LocalContext.current.applicationContext
    return produceState(context.isOnline(), context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }

            override fun onLost(network: Network) {
                value = false
            }
        }
        val registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
        awaitDispose { if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }
}

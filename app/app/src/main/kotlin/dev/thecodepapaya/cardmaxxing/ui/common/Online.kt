package dev.thecodepapaya.cardmaxxing.ui.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** False only when the phone says there is no internet connection; true when it cannot tell. */
fun Context.isOnline(): Boolean = runCatching {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}.getOrDefault(true)

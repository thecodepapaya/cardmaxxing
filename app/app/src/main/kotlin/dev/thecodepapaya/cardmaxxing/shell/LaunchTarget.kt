package dev.thecodepapaya.cardmaxxing.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A screen something outside the app asked for, such as the new-card notification. MainActivity records it from its
 * intent; the shell opens it once and clears it. It waits here while onboarding is still showing.
 */
object LaunchTarget {
    private val target = MutableStateFlow<TopLevelDestination?>(null)
    val pending: StateFlow<TopLevelDestination?> = target.asStateFlow()

    fun request(destination: TopLevelDestination) { target.value = destination }

    fun clear() { target.value = null }
}

/** Opens the pending [LaunchTarget], if any, at its root: never a card detail left open on that tab. Call inside [AppShell], after its NavHost, so the graph is set. */
@Composable
fun LaunchTargetEffect(navigator: ShellNavigator) {
    val pending by LaunchTarget.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pending, navigator) {
        pending?.let {
            LaunchTarget.clear()
            navigator.openTabRoot(it)
        }
    }
}

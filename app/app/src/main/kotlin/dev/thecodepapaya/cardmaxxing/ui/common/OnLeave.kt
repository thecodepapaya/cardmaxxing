package dev.thecodepapaya.cardmaxxing.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Runs [block] when the caller leaves the screen for good. A configuration change (rotation, theme, font size) also
 * takes the composition down, but the screen comes straight back with its saved state, so [block] is not run then: a
 * decision kept in `rememberSaveable` is still there to be applied when its sheet closes.
 *
 * The ViewModel may be cleared right before or after [block], so a write started here must not run in viewModelScope
 * (see `UiEnv.appScope`).
 */
@Composable
internal fun OnLeave(block: () -> Unit) {
    val activity = LocalContext.current.findActivity()
    val latest by rememberUpdatedState(block)
    DisposableEffect(activity) {
        onDispose { if (activity?.isChangingConfigurations != true) latest() }
    }
}

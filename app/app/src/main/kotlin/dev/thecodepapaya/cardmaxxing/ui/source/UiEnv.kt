package dev.thecodepapaya.cardmaxxing.ui.source

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * What every screen ViewModel needs: the data source, a clock (fixed in tests and previews) and [appScope], the app's
 * own scope, for a write that must finish although its screen is gone. [work] is where a screen with much to join works out its
 * state, off the main thread in the app; in place when none is given (tests, previews).
 */
class UiEnv(
    val source: UiSource,
    val clock: Clock = Clock.system(INDIA),
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob()),
    val work: CoroutineContext = EmptyCoroutineContext,
) {
    fun now(): Instant = clock.instant()

    /** Today's India date. */
    fun today(): LocalDate = clock.instant().atZone(INDIA).toLocalDate()
}

/** Provided once by the navigation shell; screens read it to build their ViewModels. */
val LocalUiEnv = staticCompositionLocalOf<UiEnv> { error("LocalUiEnv not provided: wrap the screens in CompositionLocalProvider(LocalUiEnv provides …)") }

/** A factory for a ViewModel built from the environment, for `viewModel(factory = …)`. */
inline fun <reified VM : ViewModel> envFactory(env: UiEnv, crossinline create: (UiEnv) -> VM): ViewModelProvider.Factory =
    viewModelFactory { initializer { create(env) } }

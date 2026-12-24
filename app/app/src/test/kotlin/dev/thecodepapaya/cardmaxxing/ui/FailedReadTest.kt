package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.ui.cards.AddOutcome
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsViewModel
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsPresenter
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsViewModel
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import java.io.IOException
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A read that fails (the database does not open) must reach the screen as a state, never crash through viewModelScope. */
@OptIn(ExperimentalCoroutinesApi::class)
class FailedReadTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val fake = FakeUiSource()
    private val source = FlakySource(fake)
    private val env = UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC))

    private class FlakySource(private val fake: FakeUiSource) : UiSource by fake {
        var failing = true
        override val catalog: Flow<CatalogSnapshot?> = flow {
            if (failing) throw IOException("database unavailable")
            emitAll(fake.catalog)
        }
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun settingsShowTheErrorAndRetryRecovers() = runTest(dispatcher) {
        val vm = SettingsViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.error)
        assertFalse(vm.state.value.loading)

        source.failing = false
        vm.retry()
        assertFalse(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.cycles.isNotEmpty())
    }

    @Test fun settingsSayHowManyMessagesWereGivenUp() = runTest(dispatcher) {
        source.failing = false
        val vm = SettingsViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertEquals(0, vm.state.value.missedCount)
        fake.setupProgress.update { it.copy(missedMessages = 2) }
        assertEquals(2, vm.state.value.missedCount)
        assertEquals("2 past messages are missing", SettingsPresenter.missedTitle(2))
        assertEquals("1 past message is missing", SettingsPresenter.missedTitle(1))
    }

    @Test fun addingACardThatIsThereSaysSoWithoutTheCatalog() = runTest(dispatcher) {
        val card = FakeData.instruments.first { it.isCard && it.productId != null && !it.archived }
        val vm = CardsViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.error)
        vm.addCard(card.productId!!, card.last4)
        val outcome = vm.state.value.added
        assertTrue("$outcome", outcome is AddOutcome.Refused && outcome.reason.startsWith("Already in your cards"))
    }
}

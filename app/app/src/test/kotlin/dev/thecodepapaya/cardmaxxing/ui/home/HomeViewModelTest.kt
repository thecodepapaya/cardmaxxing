package dev.thecodepapaya.cardmaxxing.ui.home

import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.core.model.Event
import java.io.IOException
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val clock = Clock.fixed(FakeData.NOW, ZoneOffset.UTC)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    /** A source whose events flow fails until [failing] is cleared. */
    private class FlakySource(private val fake: FakeUiSource = FakeUiSource()) : UiSource by fake {
        var failing = true
        override val events: Flow<List<Event>> = flow {
            if (failing) throw IOException("database unavailable")
            emitAll(fake.events)
        }
    }

    @Test fun initialStateIsLoadingWithTheDate() {
        val vm = HomeViewModel(UiEnv(FakeUiSource(), clock))
        assertTrue(vm.state.value.loading)
        assertEquals("Wednesday, 23 December", vm.state.value.dateLine)
    }

    @Test fun failureShowsErrorAndRetryRecovers() = runTest(dispatcher) {
        val source = FlakySource()
        val vm = HomeViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }

        assertFalse(vm.state.value.loading)
        assertEquals(HomeViewModel.LOAD_ERROR, vm.state.value.error)
        assertEquals("Wednesday, 23 December", vm.state.value.dateLine)

        source.failing = false
        vm.retry()
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertEquals(4, vm.state.value.headline?.available)
        // Both unread messages are from this month.
        assertEquals("2 messages not counted", vm.state.value.spent?.note)
    }

    @Test fun readingProgressFollowsTheImportAndGoesAwayWithIt() = runTest(dispatcher) {
        val source = FakeUiSource()
        val vm = HomeViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        fun now(b: BackfillProgress) { source.setupProgress.value = source.setupProgress.value.copy(backfill = b) }
        now(BackfillProgress.Running(0, null))
        assertTrue(vm.state.value.readingMessages)
        assertNull(vm.state.value.reading)
        now(BackfillProgress.Running(1_240, 3_800))
        assertEquals(ReadingUi(0.32f, "Read 1,240 of 3,800 messages"), vm.state.value.reading)
        now(BackfillProgress.Done(3_800, 90, 0))
        assertFalse(vm.state.value.readingMessages)
        assertNull(vm.state.value.reading)
    }
}

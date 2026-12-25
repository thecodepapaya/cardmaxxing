package dev.thecodepapaya.cardmaxxing.ui.common

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailScreen
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsScreen
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendFilters
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPresenter
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendScreen
import java.time.ZoneOffset
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Two accounts of one bank with the same last four show six digits (`Names.ending`, P42): they must fit wherever four do. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class SharedEndingsScreenshotTest : ScreenshotTest() {
    private val savings = FakeData.instruments.single { it.id == FakeData.SAVINGS }.copy(last4 = "991301")
    private val instruments = FakeData.instruments.filterNot { it.id == savings.id } + savings + savings.copy(id = InstrumentId("acct-t"), last4 = "881301")
    private val now = FakeData.TODAY.atTime(12, 0).toInstant(ZoneOffset.ofHoursMinutes(5, 30))

    @Test fun cards() = captureVariants("shared_endings_cards") {
        CardsScreen(CardsPresenter.build(FakeData.catalog, instruments.filterNot { it.isCard }, FakeData.balances, now, FakeData.TODAY, events = FakeData.events))
    }

    @Config(qualifiers = "w360dp-h900dp-xhdpi")
    @Test fun detail() = captureVariants("shared_endings_detail", heightDp = 900) {
        CardDetailScreen(
            CardDetailPresenter.build(savings.id, FakeData.catalog, instruments, FakeData.events, FakeData.balances, FakeData.cycles, null, now, FakeData.TODAY),
            onBack = {},
        )
    }

    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun spend() = captureVariants("shared_endings_spend", heightDp = 2400) {
        SpendScreen(SpendPresenter.build(SpendFakeData.catalog, instruments, SpendFakeData.events, SpendFilters(), FakeData.TODAY))
    }
}

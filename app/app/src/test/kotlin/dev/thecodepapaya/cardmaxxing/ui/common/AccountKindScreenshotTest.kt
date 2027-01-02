package dev.thecodepapaya.cardmaxxing.ui.common

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityScreen
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailScreen
import dev.thecodepapaya.cardmaxxing.ui.carddetail.OwnMoveSheet
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsScreen
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.spend.CardSheet
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendFilters
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPresenter
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An account whose bank calls it a PPF (P101) is shown as one: in the list, on its own page, in the picker and where money went to it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class AccountKindScreenshotTest : ScreenshotTest() {
    private val savings = FakeData.instruments.single { it.id == FakeData.SAVINGS }
    private val ppf = savings.copy(id = InstrumentId("acct-ppf"), last4 = "4082", accountKind = AccountKind.PPF)
    private val girl = savings.copy(id = InstrumentId("acct-ssy"), last4 = "6150", accountKind = AccountKind.SUKANYA_SAMRIDDHI)
    private val instruments = FakeData.instruments + ppf + girl
    private val now = FakeData.TODAY.atTime(12, 0).toInstant(ZoneOffset.ofHoursMinutes(5, 30))
    private val balances = FakeData.balances + FakeData.balances.filter { it.anchor.instrumentId == savings.id }.map { it.copy(anchor = it.anchor.copy(instrumentId = ppf.id)) }
    private val moved = FakeData.events.filterIsInstance<Spend>().first().let {
        OwnTransfer(
            id = EventId("evt-to-ppf"), instrumentId = savings.id, occurredAt = now, source = it.source, amount = it.amount, rail = Rail.BANK_TRANSFER, balanceAfter = null, to = ppf.id,
        )
    }

    private fun detail(of: InstrumentId) =
        CardDetailPresenter.build(of, FakeData.catalog, instruments, FakeData.events + moved, balances, FakeData.cycles, null, now, FakeData.TODAY)

    @Test fun cards() = captureVariants("account_kind_cards") {
        CardsScreen(CardsPresenter.build(FakeData.catalog, instruments.filterNot { it.isCard }, balances, now, FakeData.TODAY, events = FakeData.events))
    }

    @Test fun `hidden cards`() = captureVariants("account_kind_hidden") {
        CardsScreen(CardsPresenter.build(FakeData.catalog, listOf(savings, ppf.copy(archived = true)), balances, now, FakeData.TODAY, events = FakeData.events), initialHiddenExpanded = true)
    }

    @Config(qualifiers = "w360dp-h900dp-xhdpi")
    @Test fun detail() = captureVariants("account_kind_detail", heightDp = 900) { CardDetailScreen(detail(ppf.id), onBack = {}) }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun transfer() = captureVariants("account_kind_transfer", heightDp = 1600) { CardDetailScreen(detail(savings.id), onBack = {}) }

    @Test fun `all activity of it`() = captureVariants("account_kind_activity") { CardActivityScreen(CardActivityPresenter.build(ppf.id, FakeData.catalog, instruments, FakeData.events.filterIsInstance<Spend>().take(2).map { it.copy(instrumentId = ppf.id) }, FakeData.TODAY), onBack = {}) }

    @Config(qualifiers = "w360dp-h900dp-xhdpi")
    @Test fun `all activity with money to it`() = captureVariants("account_kind_activity_transfer", heightDp = 900) { CardActivityScreen(CardActivityPresenter.build(savings.id, FakeData.catalog, instruments, FakeData.events + moved, FakeData.TODAY), onBack = {}) }

    @Test fun transferSheet() = captureVariants("account_kind_transfer_sheet") {
        val row = detail(savings.id).recent.first { it.toAccount != null }
        SheetPreview { OwnMoveSheet(row, row.move!!, onSay = {}) }
    }

    @Test fun picker() = captureVariants("account_kind_picker") {
        SheetPreview { CardSheet(SpendPresenter.build(FakeData.catalog, instruments, FakeData.events, SpendFilters(), FakeData.TODAY), onPick = {}) }
    }

    /** 320dp at font scale 2, with a long name: the kind is whole, and so is the day of a transfer. */
    private val long = ppf.copy(nickname = "Long-term savings for the family home")

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight cards`() = captureTight("account_kind_cards", heightDp = 1600) {
        CardsScreen(CardsPresenter.build(FakeData.catalog, listOf(savings, long, girl), balances, now, FakeData.TODAY, events = FakeData.events))
    }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight hidden`() = captureTight("account_kind_hidden", heightDp = 1600) {
        CardsScreen(CardsPresenter.build(FakeData.catalog, listOf(savings, long.copy(archived = true)), balances, now, FakeData.TODAY, events = FakeData.events), initialHiddenExpanded = true)
    }

    @Test fun `tight detail`() = captureTight("account_kind_detail") { CardDetailScreen(detail(ppf.id), onBack = {}) }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight activity`() = captureTight("account_kind_activity_transfer", heightDp = 1600) {
        CardActivityScreen(CardActivityPresenter.build(savings.id, FakeData.catalog, instruments, FakeData.events + moved.copy(to = girl.id), FakeData.TODAY), onBack = {})
    }

    @Test fun `tight activity of it`() = captureTight("account_kind_activity") {
        CardActivityScreen(CardActivityPresenter.build(girl.id, FakeData.catalog, instruments, emptyList(), FakeData.TODAY), onBack = {})
    }

    @Test fun `tight transfer sheet`() = captureTight("account_kind_transfer_sheet") {
        val row = detail(savings.id).recent.first { it.toAccount != null }
        SheetPreview { OwnMoveSheet(row, row.move!!, onSay = {}) }
    }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight picker`() = captureTight("account_kind_picker", heightDp = 1600) {
        SheetPreview { CardSheet(SpendPresenter.build(FakeData.catalog, instruments - ppf + long, FakeData.events, SpendFilters(), FakeData.TODAY), onPick = {}) }
    }

    @Test fun `the kind is no part of the name`() {
        assertEquals("Meridian bank account ending 4082", Names(FakeData.catalog, instruments).withEnding(ppf))
    }
}

package dev.thecodepapaya.cardmaxxing.ui.common

import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityScreen
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailScreen
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsScreen
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.preview.AbroadSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Other countries" (ui-design.md, P104): the section, a card's and an account's own page, the choice, and what is hidden. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class AbroadScreenshotTest : ScreenshotTest() {
    private val savings = FakeData.instruments.single { it.id == FakeData.SAVINGS }
    private val few = AbroadSamples.all + savings
    private val hidden = listOf(savings.copy(archived = true), AbroadSamples.credit.copy(archived = true), AbroadSamples.account.copy(archived = true), AbroadSamples.debit)

    @Test fun cards() = captureVariants("abroad_cards") { CardsScreen(AbroadSamples.cards(few)) }

    @Test fun `hidden list`() = captureVariants("abroad_hidden") { CardsScreen(AbroadSamples.cards(hidden), initialHiddenExpanded = true) }

    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    @Test fun account() = captureVariants("abroad_account", heightDp = 1200) { CardDetailScreen(AbroadSamples.detail(AbroadSamples.ACCOUNT), onBack = {}) }

    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    @Test fun card() = captureVariants("abroad_card", heightDp = 1200) {
        CardDetailScreen(AbroadSamples.detail(AbroadSamples.CREDIT, AbroadSamples.instruments.map { if (it.isAbroad) it.copy(countsInSpend = true) else it }), onBack = {})
    }

    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    @Test fun `hidden card's page`() = captureVariants("abroad_hidden_card", heightDp = 1200) { CardDetailScreen(AbroadSamples.detail(AbroadSamples.CREDIT, hidden), onBack = {}) }

    @Test fun activity() = captureVariants("abroad_activity") { CardActivityScreen(AbroadSamples.activity(AbroadSamples.CREDIT), onBack = {}) }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight cards`() = captureTight("abroad_cards", heightDp = 1600) { CardsScreen(AbroadSamples.cards(few)) }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight hidden`() = captureTight("abroad_hidden", heightDp = 1600) { CardsScreen(AbroadSamples.cards(hidden), initialHiddenExpanded = true) }

    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun `tight card`() = captureTight("abroad_card", heightDp = 1600) { CardDetailScreen(AbroadSamples.detail(AbroadSamples.CREDIT), onBack = {}) }
}

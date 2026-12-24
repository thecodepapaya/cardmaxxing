package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus

/**
 * Every design-system component with synthetic sample data, in pages that each fit a 360x800dp phone screen.
 * Rendered by the screenshot test (DesignGalleryScreenshotTest) and shown in previews. All names, digits and
 * merchants are made up.
 */
object DesignGallery {
    val pages: List<Pair<String, @Composable () -> Unit>> = listOf(
        "0_tokens" to { TokensPage() },
        "1_money" to { MoneyPage() },
        "2_rows" to { RowsPage() },
        "3_benefits" to { BenefitsPage() },
        "4_feedback" to { FeedbackPage() },
        "5_controls" to { ControlsPage() },
        "6_sheet" to { SheetPage() },
        "7_loading" to { LoadingPage() },
        "8_screen" to { SampleScreen() },
    )
}

@Composable
private fun Page(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.md)) { content() }
}

/**
 * Every token on one page: the surface ladder, text levels, accent and semantic tones, the series and card faces,
 * the type scale and the radii. Rendered in both themes, so the dark-first palette and its light derivation sit side
 * by side.
 */
@Composable
fun TokensPage() = Page {
    val s = MaterialTheme.colorScheme
    val c = CcTheme.colors
    SectionTitle("Surfaces")
    Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        listOf("Canvas" to s.background, "S1" to c.card, "S2" to s.surfaceContainer, "S3" to s.surfaceContainerHigh, "S4" to s.surfaceContainerHighest)
            .forEach { (n, col) -> Swatch(n, col, Modifier.weight(1f)) }
    }
    SectionTitle("Ink and tones")
    Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        listOf("Ink" to s.onSurface, "Muted" to s.onSurfaceVariant, "Faint" to c.inkFaint, "Iris" to s.primary, "Up" to c.positive, "Soon" to c.warning, "Wrong" to s.error)
            .forEach { (n, col) -> Swatch(n, col, Modifier.weight(1f), small = true) }
    }
    SectionTitle("Series and card faces")
    Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        c.series.forEach { col -> Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(Radii.sm)).background(col)) }
    }
    Row(Modifier.gutter(), horizontalArrangement = Arrangement.SpaceBetween) {
        repeat(6) { i -> CardGlyph("44${i}1", glyphIdFor(i)) }
    }
    SectionTitle("Type")
    CcCard(Modifier.gutter(), spacing = Spacing.sm) {
        MoneyText("₹1,02,450", style = CcTheme.numbers.hero)
        Text("Display · Manrope", style = MaterialTheme.typography.headlineLarge)
        Text("Section title and card title", style = MaterialTheme.typography.titleMedium)
        Text("Body copy in Inter reads well at small sizes, with tabular ₹12,480.50 figures.", style = MaterialTheme.typography.bodyMedium, color = s.onSurfaceVariant)
        Text("Caption · From your bank · 2 hours ago", style = MaterialTheme.typography.bodySmall, color = c.inkFaint)
    }
    SectionTitle("Radii and edge")
    Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        listOf(Radii.sm, Radii.md, Radii.lg, Radii.xl).forEach { r ->
            Box(Modifier.weight(1f).height(56.dp).raisedSurface(shape = RoundedCornerShape(r)), contentAlignment = Alignment.Center) {
                Text("${r.value.toInt()}", style = CcTheme.numbers.small, color = s.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Swatch(name: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier, small: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xs), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().height(if (small) 28.dp else 44.dp).clip(RoundedCornerShape(Radii.md)).background(color)
                .border(Sizes.hairline, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f), RoundedCornerShape(Radii.md)),
        )
        Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** An instrument id whose card face is series [index], for the gallery. */
private fun glyphIdFor(index: Int): dev.thecodepapaya.cardmaxxing.core.model.InstrumentId {
    var n = 0
    while (true) {
        val id = dev.thecodepapaya.cardmaxxing.core.model.InstrumentId("gallery-$n")
        if (Math.floorMod(dev.thecodepapaya.cardmaxxing.ui.format.Format.cardSeries(id), 6) == index) return id
        n++
    }
}

@Composable
fun MoneyPage() = Page {
    MoneyHeadline(
        label = "Spent this month",
        amount = "₹1,02,450.50",
        caption = "86 transactions, after refunds",
        modifier = Modifier.gutter(),
    )
    Spacer(Modifier.height(Spacing.xs))
    StatTileRow {
        StatTile("Since your last bill", "₹18,240", tile(), supporting = "Next bill on 14 Jan")
        StatTile("Expected bill", "₹42,300", tile(), supporting = "Due 3 Feb", estimated = true)
    }
    SectionTitle("Spend to unlock")
    CcCard(Modifier.gutter()) {
        Text("Quarterly lounge unlock · Aurora ending 4401", style = MaterialTheme.typography.titleSmall)
        ThresholdProgress("₹42,300", "₹50,000", 0.846f, met = false, remaining = "₹7,700", window = "1 Jan – 31 Mar")
    }
    CcCard(Modifier.gutter()) {
        ThresholdProgress("₹1,20,000", "₹1,00,000", 1f, met = true, window = "anniversary year to 4 Aug")
    }
    SectionTitle("By category", actionLabel = "See all", onAction = {})
    CardGroup(
        listOf(Triple("Groceries", "₹12,480", 1f), Triple("Dining out", "₹8,215.40", 0.66f), Triple("Fuel", "₹4,900", 0.39f), Triple("Travel", "₹2,150", 0.17f)),
        Modifier.gutter(),
        dividerInset = Spacing.lg,
    ) { (label, amount, f) ->
        val i = listOf("Groceries", "Dining out", "Fuel", "Travel").indexOf(label)
        BreakdownRow(label, amount, f, seriesIndex = i, share = "${(f * 45).toInt()}%")
    }
}

@Composable
fun RowsPage() = Page {
    SectionTitle("Cards")
    CardGroup(listOf("Aurora Credit" to "4401", "Harbor Rewards" to "7720", "Meadow Debit" to "1093"), Modifier.gutter(), dividerInset = GlyphRowInset) { (name, last4) ->
        ListRow(
            "$name ending $last4",
            supporting = if (last4 == "7720") "Choose which card this is" else "Northwind Bank · Credit card",
            supportingColor = if (last4 == "7720") CcTheme.colors.warning else androidx.compose.ui.graphics.Color.Unspecified,
            leading = { CardGlyph(last4, dev.thecodepapaya.cardmaxxing.core.model.InstrumentId(name)) },
            onClick = {},
        )
    }
    SectionTitle("Balances")
    CardGroup(listOf(0, 1), Modifier.gutter()) { i ->
        if (i == 0) BalanceLine("Available balance", "₹64,210.75", "Updated 2 hours ago", estimated = false, name = "Meadow Savings ending 1093")
        else BalanceLine("Available limit", "₹1,48,900", "Last bank update yesterday", estimated = true, name = "Aurora Credit ending 4401")
    }
    SectionTitle("Bills to pay")
    CardGroup(listOf(0, 1, 2), Modifier.gutter()) { i ->
        when (i) {
            0 -> DueLine("Harbor Rewards ending 7720", "28", "Dec", "was due 2 days ago", "₹8,450", minimumDue = "₹500", urgency = Tone.Negative)
            1 -> DueLine("Aurora Credit ending 4401", "2", "Jan", "due in 3 days", "₹24,118.20", minimumDue = "₹1,210", urgency = Tone.Warning)
            else -> DueLine("Cedar Platinum ending 5531", "19", "Jan", "due in 20 days", "₹11,900", predicted = true)
        }
    }
}

@Composable
fun BenefitsPage() = Page {
    var period by remember { mutableStateOf(1) }
    ChipRow {
        listOf("This bill", "This month", "Last month", "This year").forEachIndexed { i, p -> SelectChip(p, period == i, { period = i }) }
    }
    Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        StatusChip("Ready to use", tone = EntitlementStatus.UNLOCKED.tone())
        StatusChip("Met", tone = Tone.Positive, icon = CcIcons.Check)
        StatusChip("Needs a detail", tone = EntitlementStatus.NEEDS_SETUP.tone())
        StatusChip("Expected")
    }
    // The one benefit card, in each of its shapes: count and action, gate, earn cap, card not chosen yet.
    BenefitCard(
        headline = "Domestic airport lounge visits",
        supporting = "Northwind Aurora Credit ending\u00A04401",
        status = "Ready to use",
        statusTone = EntitlementStatus.UNLOCKED.tone(),
        icon = BenefitType.DOMESTIC_AIRPORT_LOUNGE.icon(),
        count = 2,
        countCaption = "of 4 visits left this quarter",
        explanation = "Comes with your card.",
        caption = "Use by 31 Dec",
        actionLabel = "Mark a visit used",
        onAction = {},
        actionDescription = "Mark a visit used on Northwind Aurora Credit ending 4401",
        modifier = Modifier.gutter(),
    )
    BenefitCard(
        headline = "Renewal fee waiver",
        supporting = "Lakeshore Harbor Rewards ending\u00A07720",
        status = "In progress",
        statusTone = EntitlementStatus.IN_PROGRESS.tone(),
        icon = BenefitType.FEE_WAIVER.icon(),
        explanation = "Spend ₹87,600 more by 4 Aug 2027 to get this.",
        progress = { ThresholdProgress("₹2,12,400", "₹3,00,000", 0.708f, met = false, remaining = "₹87,600") },
        modifier = Modifier.gutter(),
    )
    BenefitCard(
        headline = "5% cashback on dining",
        supporting = "Cedar Platinum ending\u00A05531",
        status = "Limit reached",
        statusTone = EntitlementStatus.CAPPED.tone(),
        icon = BenefitType.CASHBACK.icon(),
        explanation = "You've got the most this month.",
        progress = { EarnCapProgress("₹500", "of ₹500 this month", 1f, capped = true) },
        modifier = Modifier.gutter(),
    )
    BenefitCard(
        headline = "Railway lounge visits",
        supporting = "Meadow Debit ending\u00A01093",
        status = "Needs a detail",
        statusTone = EntitlementStatus.NEEDS_SETUP.tone(),
        icon = BenefitType.RAILWAY_LOUNGE.icon(),
        explanation = "Tell us which card this is to see your visits.",
        modifier = Modifier.gutter(),
    )
}

@Composable
fun FeedbackPage() = Page {
    Banner("Have a look and decide what to do with each one.", Modifier.gutter(), title = "3 messages we couldn't read", actionLabel = "Open", onAction = {})
    Banner("We found a card ending 7720. Choose which card it is to see what it gets you.", Modifier.gutter(), tone = Tone.Warning)
    Banner("Couldn't check for updates. We'll try again tomorrow.", Modifier.gutter(), tone = Tone.Negative, actionLabel = "Retry", onAction = {})
    Banner("Two of your cards have new benefits.", Modifier.gutter(), tone = Tone.Positive)
    CcCard(Modifier.gutter(), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        EmptyState(
            title = "No bills right now",
            body = "Your bills show up here when your bank texts you about them.",
        )
    }
    CcCard(Modifier.gutter(), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        ErrorState("Couldn't load your spending", "Give it another try.", onRetry = {})
    }
}

@Composable
fun ControlsPage() = Page {
    var q by remember { mutableStateOf("") }
    var adv by remember { mutableStateOf(true) }
    ChipRow {
        PickerChip("This month", "Period", {})
        PickerChip("Aurora Credit ending 4401", "Card", {}, active = true)
        PickerChip("Any payment", "Paid by", {})
    }
    SearchField(q, { q = it }, "City, airport or station code", Modifier.gutter())
    SearchField("BLR", {}, "City, airport or station code", Modifier.gutter())
    CardGroup(listOf(0, 1, 2), Modifier.gutter()) { i ->
        when (i) {
            0 -> SwitchRow("Advanced settings", adv, { adv = it }, supporting = "Bill dates and updates")
            1 -> ListRow("Messages we couldn't read", supporting = "3 waiting", leading = { IconTile(CcIcons.Review) }, onClick = {})
            else -> ListRow("Privacy", supporting = "What stays on this phone", leading = { IconTile(CcIcons.Shield, tone = Tone.Positive) }, onClick = {})
        }
    }
    var seg by remember { mutableIntStateOf(0) }
    var chip by remember { mutableIntStateOf(0) }
    ChipRow {
        listOf("Week", "Month", "Quarter").forEachIndexed { i, l -> SelectChip(l, chip == i, { chip = i }) }
    }
    CcCard(Modifier.gutter()) {
        Text("Theme", style = MaterialTheme.typography.bodyLarge)
        SegmentedControl(listOf("Dark", "Light", "System"), seg, { seg = it })
    }
    CcCard(Modifier.gutter()) {
        KeyValueRow("Spent this month", "₹18,240")
        KeyValueRow("Since your last bill", "₹6,105.50")
        KeyValueRow("Expected bill", "₹42,300", emphasise = true, estimated = true)
        KeyValueRow("Bill date", "14th")
    }
    Column(Modifier.gutter(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        PrimaryButton("Continue", {}, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SecondaryButton("Check for updates", {}, icon = CcIcons.Refresh)
            TextAction("Skip", {})
        }
    }
}

@Composable
fun SheetPage() = SheetPreview(Modifier.height(760.dp)) {
    SheetContent(
        title = "Send this copy?",
        supporting = "We've hidden the personal details we found. Check your name isn't there.",
        actions = {
            PrimaryButton("Send copy", {}, Modifier.fillMaxWidth(), icon = CcIcons.Send)
            SecondaryButton("Not now", {}, Modifier.fillMaxWidth())
        },
    ) {
        ScrubbedText("Txn of INR {AMT} on NWB card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl lmt INR {BAL}")
        Text("Hidden: amount, card number, date. Check that no name or number of yours is left.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun LoadingPage() = Page {
    ScreenSkeleton(rows = 3)
    SectionTitle("Setting up")
    CcCard(Modifier.gutter(), spacing = 0.dp) {
        StepRow("Cards and benefits", StepStatus.Done, detail = "412 cards")
        StepRow("Bank messages", StepStatus.Done)
        StepRow("Reading past messages", StepStatus.Running, detail = "340 of 1,200", fraction = 0.28f)
        StepRow("Finding your bill dates", StepStatus.Todo)
    }
}

/** A Home-like screen built only from design components, as a reference for screen agents. */
@Composable
fun SampleScreen() {
    ScreenScaffold(title = "Home", subtitle = "Wednesday, 23 December", actions = { IconAction(CcIcons.Review, "Messages we couldn't read", {}) }) {
        item(key = "hero") {
            MoneyHeadline("Spent this month", "₹48,215", Modifier.gutter(), caption = "41 transactions across 3 cards")
        }
        item(key = "tiles") {
            Column(Modifier.padding(top = Spacing.lg)) {
                StatTileRow {
                    StatTile("Lounge visits", "3", tile(), supporting = "2 airport · 1 railway", tone = Tone.Accent)
                    StatTile("Next due", "₹24,118", tile(), supporting = "Aurora · in 3 days", tone = Tone.Warning)
                }
            }
        }
        item(key = "banner") { Banner("We found a card ending 7720.", Modifier.gutter().padding(top = Spacing.lg), tone = Tone.Warning, actionLabel = "Choose card", onAction = {}) }
        sectionHeader("dues", "Bills to pay")
        item(key = "dues") {
            CardGroup(listOf(0, 1), Modifier.gutter()) { i ->
                if (i == 0) DueLine("Aurora Credit ending 4401", "2", "Jan", "due in 3 days", "₹24,118.20", minimumDue = "₹1,210", urgency = Tone.Warning, onClick = {})
                else DueLine("Cedar Platinum ending 5531", "19", "Jan", "due in 20 days", "₹11,900", predicted = true, onClick = {})
            }
        }
        sectionHeader("balances", "Balances")
        item(key = "balances") {
            CardGroup(listOf(0), Modifier.gutter()) {
                BalanceLine("Available balance", "₹64,210.75", "Updated 2 hours ago", estimated = false, name = "Meadow Savings ending 1093", onClick = {})
            }
        }
    }
}

@CcPreviews
@Composable
private fun TokensPagePreview() = PreviewSurface { TokensPage() }

@CcPreviews
@Composable
private fun MoneyPagePreview() = PreviewSurface { MoneyPage() }

@CcPreviews
@Composable
private fun RowsPagePreview() = PreviewSurface { RowsPage() }

@CcPreviews
@Composable
private fun BenefitsPagePreview() = PreviewSurface { BenefitsPage() }

@CcPreviews
@Composable
private fun FeedbackPagePreview() = PreviewSurface { FeedbackPage() }

@CcPreviews
@Composable
private fun ControlsPagePreview() = PreviewSurface { ControlsPage() }

@CcPreviews
@Composable
private fun SheetPagePreview() = PreviewSurface { SheetPage() }

@CcPreviews
@Composable
private fun LoadingPagePreview() = PreviewSurface { LoadingPage() }

@Preview(name = "Screen light", widthDp = 360, heightDp = 800)
@Preview(name = "Screen dark", widthDp = 360, heightDp = 800, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SampleScreenPreview() = PreviewSurface { SampleScreen() }

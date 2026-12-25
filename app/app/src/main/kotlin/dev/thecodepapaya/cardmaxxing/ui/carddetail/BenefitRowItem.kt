package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.design.rowClick
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitMore
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitItem
import dev.thecodepapaya.cardmaxxing.ui.design.EarnCapProgress
import dev.thecodepapaya.cardmaxxing.ui.design.ThresholdProgress
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.tone

/**
 * A [BenefitRow] drawn as the design system's [BenefitItem]: one figure, and the why, the how and the terms behind a
 * tap. Card detail and Benefits both go through here, so a benefit cannot be drawn two ways. What cannot be used or
 * unlocked now ([BenefitStage.REST]) is quieter: no figure, its state in words under the title.
 *
 * [cardLabel] is the card named under the title on screens that list many cards; [cardName] names it for TalkBack.
 */
@Composable
fun BenefitRowItem(
    row: BenefitRow,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    cardLabel: String? = null,
    cardName: String? = null,
    onLogUse: (() -> Unit)? = null,
    /** A marked use is being saved. */
    logging: Boolean = false,
    onRemoveUse: (EventId) -> Unit = {},
) {
    val quiet = row.stage == BenefitStage.REST
    val gate = row.gate
    val earnValue = row.earnValue
    val canLog = row.canLogUse && onLogUse != null
    BenefitItem(
        headline = row.title,
        status = if (quiet || row.stage == BenefitStage.NOW) "" else row.statusLabel,
        explanation = row.explanation,
        expanded = expanded,
        onToggle = onToggle,
        modifier = modifier,
        statusTone = if (quiet) Tone.Neutral else row.status.tone(),
        icon = row.type.icon(),
        supporting = listOfNotNull(cardLabel, row.statusLabel.takeIf { quiet && it.isNotEmpty() }).joinToString(" · ").ifEmpty { null },
        count = row.count.takeIf { !quiet },
        countCaption = row.countCaption,
        countTotal = row.countTotal,
        caption = row.caption,
        progress = when {
            quiet -> null
            row.unlimited -> {
                { Text(Format.UNLIMITED, style = CcTheme.numbers.large, color = MaterialTheme.colorScheme.onSurface) }
            }
            gate != null -> {
                { ThresholdProgress(gate.spent, gate.threshold, gate.fraction, gate.met, remaining = gate.remaining, window = gate.window.ifBlank { null }) }
            }
            earnValue != null -> {
                { EarnCapProgress(earnValue, row.earnRest, row.earnFraction, capped = row.status == EntitlementStatus.CAPPED) }
            }
            else -> null
        },
        actionLabel = if (canLog) markUsedLabel(row.type) else null,
        onAction = if (canLog) onLogUse else null,
        actionBusy = logging,
        actionDescription = if (canLog) markUsedSpoken(row, cardName) else null,
        howTo = row.howTo,
        terms = row.terms,
        onOpenTerms = openTerms(row.termsUrl),
        note = row.note,
        marks = row.marks,
        onRemoveMark = { onRemoveUse(EventId(it)) },
    )
}

/**
 * A benefit that is only described (concierge, insurance): what it gives, in full, and on a tap the bank's condition,
 * how to use it and where the terms come from. [title] is the card on Benefits, the benefit on Card detail; [named] adds
 * the benefit's own title, for a card with two of one kind.
 */
@Composable
internal fun DescribedBenefitRow(row: BenefitRow, title: String, expanded: Boolean, onToggle: () -> Unit, named: Boolean = false, leading: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .rowClick(onToggle, if (expanded) "Hide details" else "Show details")
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading()
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                if (named) Text(row.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                row.gives?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        AnimatedReveal(expanded) {
            BenefitMore(row.explanation, Modifier.padding(top = Spacing.md), howTo = row.howTo, terms = row.terms, onOpenTerms = openTerms(row.termsUrl), note = row.note)
        }
    }
}

/** The one-tap record of a use (D24), worded the same on every screen: "Mark a visit used", "Mark a round used". */
internal fun markUsedLabel(type: BenefitType): String =
    Format.useNoun(type).let { if (it == "use") "Mark one used" else "Mark a $it used" }

/** [markUsedLabel] for TalkBack, with the benefit and the card. */
internal fun markUsedSpoken(row: BenefitRow, cardName: String?): String =
    "Mark one ${Format.useNoun(row.type)} used: ${row.title}" + cardName?.let { " on $it" }.orEmpty()

/** Opens the bank's page in the browser; null without a page. A phone with no browser does nothing. */
@Composable
internal fun openTerms(url: String?): (() -> Unit)? {
    val handler = LocalUriHandler.current
    return url?.let { page -> { runCatching { handler.openUri(page) }; Unit } }
}

package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRow
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitStage
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.DueUrgency
import dev.thecodepapaya.cardmaxxing.ui.common.Bills
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One card the user can pick as theirs. [sameIssuer] options are listed first, under the bank's name. */
@Immutable
data class ProductOption(
    val productId: String,
    val name: String,
    val detail: String,
    val sameIssuer: Boolean = false,
    /** [detail] without the issuer, for lists already grouped under the issuer's name (`RuPay · works with UPI`). */
    val shortDetail: String = detail,
    val kind: InstrumentKind = InstrumentKind.CREDIT_CARD,
)

/**
 * A balance as the Cards list shows it (D46, D47): the figure, what kind it is, and where it came from. An estimate
 * carries `≈` (drawn by MoneyText) and says so in [provenance]. Re-anchoring is never marked.
 */
@Immutable
data class BalanceUi(
    /** "Available limit", "Available balance", "Outstanding". */
    val label: String,
    /** `Format.money` string, without the `≈`. */
    val amount: String,
    /** "Updated 3 days ago" or "Last bank update yesterday". */
    val provenance: String,
    val estimated: Boolean,
)

/**
 * What matters about a card right now, at most [MAX_LINES] short lines; a line is null when there is nothing true to say
 * or something more useful took its place. One amount never appears twice.
 */
@Immutable
data class CardGlance(
    /** "₹8,450 due today", "Expected bill ≈ ₹4,500, due 1 Feb". */
    val bill: String? = null,
    val billUrgency: DueUrgency = DueUrgency.CALM,
    /** "₹4,249 spent since last bill", "₹899 spent this month". Refunds are taken off. */
    val spend: String? = null,
    /** "₹1,85,500 limit left", with `≈` when it is an estimate. */
    val limit: String? = null,
    /** "2 domestic lounge visits left", else "Spend ₹14,000 more for railway lounge visits". */
    val benefit: String? = null,
    /** [benefit] can be used now. */
    val benefitReady: Boolean = false,
) {
    /** Keeps the most useful lines: the bill, the limit, a benefit ready to use, the spending, a benefit to unlock. */
    internal fun trimmed(): CardGlance {
        var room = MAX_LINES
        fun keep(line: String?): String? = line?.takeIf { room > 0 }?.also { room-- }
        val bill = keep(bill)
        val limit = keep(limit)
        val ready = if (benefitReady) keep(benefit) else null
        val spend = keep(spend)
        val close = if (benefitReady) null else keep(benefit)
        return copy(bill = bill, spend = spend, limit = limit, benefit = ready ?: close, benefitReady = ready != null)
    }

    companion object {
        const val MAX_LINES = 3
    }
}

/** How adding a card by hand went. */
@Immutable
sealed interface AddOutcome {
    /** It is in the list; the sheet shows the card and what it gives. */
    data class Added(val id: InstrumentId) : AddOutcome

    /** Not added; [reason] says why under the digits, where the user can put it right. */
    data class Refused(val reason: String) : AddOutcome
}

/** A bank in the "Add a card" sheet with the cards it offers. */
@Immutable
data class AddCardBank(val issuerId: String, val name: String, val cards: List<ProductOption>)

@Immutable
data class InstrumentRow(
    val id: InstrumentId,
    /** Full display name with the digits (`Lakeshore Harbor Credit ending 7720`). */
    val name: String,
    val kind: InstrumentKind,
    val subtitle: String,
    /** Legacy one-line balance (`Available limit ₹1,85,500`); [balance] carries the parts and the provenance. */
    val headline: String?,
    val needsMapping: Boolean,
    val archived: Boolean,
    /** Catalog products this card can be mapped to: same issuer and kind first. Empty for bank accounts. */
    val mappingOptions: List<ProductOption>,
    /** [name] without the trailing digits, for rows whose leading glyph already shows them. */
    val title: String = name,
    /** Masked digits (4 for cards, 3 to 6 for accounts). */
    val last4: String = "",
    /** Issuer short name, when the catalog knows it. */
    val issuer: String? = null,
    /** Second line when there is no balance: issuer and network (`Lakeshore · Mastercard`); empty when unknown. */
    val detail: String = subtitle,
    val balance: BalanceUi? = null,
    /** Newly detected cards: when it was first seen (`21 Dec`). */
    val foundOn: String? = null,
    /** Newly detected cards: the caption under the name (`First seen in an SMS on 21 Dec`). */
    val foundCaption: String? = null,
    /** Null where the figures were not asked for (bank accounts, sheets). */
    val glance: CardGlance? = null,
    /** The product already chosen for this card, preselected when the user changes it. */
    val productId: String? = null,
)

/**
 * Cards screen state. [catalogReady] is false until the first catalog download; detected cards can then not be mapped
 * yet, and the screen says so instead of showing an empty picker.
 */
@Immutable
data class CardsUiState(
    val loading: Boolean = true,
    val newlyDetected: List<InstrumentRow> = emptyList(),
    val creditCards: List<InstrumentRow> = emptyList(),
    val debitCards: List<InstrumentRow> = emptyList(),
    val bankAccounts: List<InstrumentRow> = emptyList(),
    val archived: List<InstrumentRow> = emptyList(),
    val catalogReady: Boolean = true,
    /** Loading the data failed; the screen offers a retry. Nothing on the phone is lost. */
    val error: Boolean = false,
    /** Banks and cards the user can add by hand; empty until the list of cards has downloaded. */
    val banks: List<AddCardBank> = emptyList(),
    /** What each card in [banks] and in the pickers gives; null until the list of cards has downloaded. */
    val perks: CardPerks? = null,
    /** How the last "Add card" went, shown inside the sheet; null while nothing was added or it is still being saved. */
    val added: AddOutcome? = null,
    /** An "Add card" is being saved; [added] will say how it went. */
    val adding: Boolean = false,
    /** Goes up with every "Add card", so two tries that end with the same words are told apart. */
    val addAttempt: Int = 0,
    /** One-off feedback for a snackbar. */
    val message: String? = null,
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    /** [message] reports a failure: the screen plays the reject haptic instead of confirm. */
    val messageFailed: Boolean = false,
) {
    /** No instruments at all, hidden ones included. */
    val isEmpty: Boolean
        get() = newlyDetected.isEmpty() && creditCards.isEmpty() && debitCards.isEmpty() && bankAccounts.isEmpty() && archived.isEmpty()

    /** Every row by id, for the mapping sheet to find its card after a recomposition or a configuration change. */
    fun find(id: String): InstrumentRow? =
        newlyDetected.firstOrNull { it.id.value == id }
            ?: creditCards.firstOrNull { it.id.value == id }
            ?: debitCards.firstOrNull { it.id.value == id }
            ?: bankAccounts.firstOrNull { it.id.value == id }
            ?: archived.firstOrNull { it.id.value == id }
}

object CardsPresenter {

    /** Products for mapping a card: same issuer and kind first (active before discontinued), then same kind elsewhere. */
    fun mappingOptions(i: Instrument, catalog: CatalogSnapshot?): List<ProductOption> {
        if (!i.isCard || catalog == null) return emptyList()
        val wanted = if (i.kind == InstrumentKind.CREDIT_CARD) ProductKind.CREDIT else ProductKind.DEBIT
        val issuers = catalog.issuers.associateBy { it.id }
        return catalog.products.filter { it.kind == wanted }
            .sortedWith(compareBy({ it.issuerId != i.issuerId }, { it.status != ProductStatus.ACTIVE }, { it.name }))
            .map { p ->
                val rest = productFacts(p)
                val detail = (listOfNotNull(issuers[p.issuerId]?.shortName) + rest).joinToString(" · ")
                ProductOption(p.id, p.shortName, detail, sameIssuer = i.issuerId != null && p.issuerId == i.issuerId, shortDetail = rest.joinToString(" · "), kind = i.kind)
            }
    }

    private fun productFacts(p: Product): List<String> = listOfNotNull(
        networkName(p.network),
        "works with UPI".takeIf { p.upiCapable },
        "no longer issued".takeIf { p.status == ProductStatus.DISCONTINUED },
    )

    /** Every bank with at least one card, by name; its cards active first. */
    fun banks(catalog: CatalogSnapshot?): List<AddCardBank> {
        if (catalog == null) return emptyList()
        val byIssuer = catalog.products.groupBy { it.issuerId }
        return catalog.issuers.mapNotNull { issuer ->
            val products = byIssuer[issuer.id] ?: return@mapNotNull null
            AddCardBank(
                issuer.id,
                issuer.shortName,
                products.sortedWith(compareBy({ it.status != ProductStatus.ACTIVE }, { it.name })).map { p ->
                    val kind = if (p.kind == ProductKind.CREDIT) "Credit card" else "Debit card"
                    val facts = (listOf(kind) + productFacts(p)).joinToString(" · ")
                    ProductOption(p.id, p.shortName, facts, sameIssuer = true, shortDetail = facts,
                        kind = if (p.kind == ProductKind.CREDIT) InstrumentKind.CREDIT_CARD else InstrumentKind.DEBIT_CARD)
                },
            )
        }.sortedBy { it.name }
    }

    /** A card as the "Which card is this?" sheet needs it, whether or not one was chosen before; null when there is nothing to pick. */
    fun pickerRow(i: Instrument, catalog: CatalogSnapshot?, instruments: List<Instrument>, today: LocalDate): InstrumentRow? {
        val options = mappingOptions(i, catalog)
        if (options.isEmpty()) return null
        val names = Names(catalog, instruments)
        return InstrumentRow(
            id = i.id,
            name = names.withEnding(i),
            kind = i.kind,
            subtitle = "",
            headline = null,
            needsMapping = i.productId == null && !i.archived,
            archived = i.archived,
            mappingOptions = options,
            title = names.full(i),
            last4 = i.last4,
            issuer = names.issuerName(i),
            foundCaption = if (i.productId == null) foundCaption(i, today) else null,
            productId = i.productId,
        )
    }

    private fun foundCaption(i: Instrument, today: LocalDate): String =
        "First seen in an SMS on " + Format.date(i.discoveredAt.atZone(INDIA).toLocalDate(), today)

    /** The card's few lines for the list: its bill, what was spent, and the best thing it gives now. */
    private fun glance(
        i: Instrument,
        names: Names,
        catalog: CatalogSnapshot?,
        events: List<Event>,
        cycles: List<BillingCycleEstimate>,
        entitlements: List<Entitlement>,
        balance: BalanceEstimate?,
        today: LocalDate,
    ): CardGlance {
        var bill: String? = null
        var billed: Paise? = null
        var urgency = DueUrgency.CALM
        var spend: String? = null
        var spendInBill = false
        val limit = balance?.takeIf { it.anchor.kind == BalanceKind.AVAILABLE_CREDIT_LIMIT }?.let {
            (if (it.basis == BalanceBasis.ESTIMATED) "≈\u00A0" else "") + Format.money(it.amount) + " limit left"
        }
        if (i.kind == InstrumentKind.CREDIT_CARD) {
            val estimate = Bills.effectiveEstimate(i, cycles.firstOrNull { it.instrumentId == i.id }, names.issuer(i.issuerId)?.typicalGraceDays)
            Bills.currentDue(i, events, estimate, today)?.let { due ->
                val amount = Bills.remaining(due)
                billed = amount
                if (due.status == DueStatus.PREDICTED) {
                    if (amount != null && amount.value > 0) bill = "Expected bill ≈\u00A0${Format.money(amount)}, due ${Format.date(due.dueDate, today)}"
                } else {
                    val whenDue = Format.dueIn(due.dueDate, today)
                    bill = if (amount != null) "${Format.money(amount)} $whenDue" else "Amount not known, $whenDue"
                    val days = ChronoUnit.DAYS.between(today, due.dueDate)
                    urgency = when {
                        due.status == DueStatus.OVERDUE || days < 0 -> DueUrgency.OVERDUE
                        days <= 3 -> DueUrgency.SOON
                        else -> DueUrgency.CALM
                    }
                }
            }
            Bills.forecast(i, events, estimate, today)?.let {
                // Often the expected bill is exactly what was spent since the last one: one line says it.
                if (bill != null && it.unbilledSpend == billed) spendInBill = true
                else spend = Format.money(it.unbilledSpend) + " spent since last bill"
            }
        }
        if (spend == null && !spendInBill) spend = Format.money(Ledger.totals(events, i.id, Ledger.month(today), today).net) + " spent this month"

        val rules = catalog?.benefitRules?.associateBy { it.id }.orEmpty()
        val rows = entitlements.filter { it.instrumentId == i.id }
            .map { CardDetailPresenter.benefitRow(it, rules[it.ruleId]?.title ?: Format.benefitType(it.benefitType), today, rules[it.ruleId]) }
        val ready = rows.filter { it.stage == BenefitStage.NOW && (it.count ?: 0) > 0 }.maxByOrNull { it.count ?: 0 }
        val close = rows.filter { it.stage == BenefitStage.CLOSE }.maxByOrNull { it.gate?.fraction ?: 0f }
        val benefit = when {
            ready != null -> {
                val n = ready.count ?: 0
                // One line on a narrow phone: "domestic lounge" can only be an airport's.
                val noun = midSentence(ready).replace("domestic airport lounge", "domestic lounge")
                if (Format.isLounge(ready.type)) "$n ${if (n == 1) noun.removeSuffix("s") else noun} left" else "$n left: ${ready.title}"
            }
            close != null -> close.gate?.let { g -> "Spend ${g.remaining} more for ${midSentence(close)}" }
            else -> null
        }
        return CardGlance(bill, urgency, spend, limit, benefit, benefitReady = ready != null).trimmed()
    }

    /** A benefit's title inside a sentence. Only our own wording is lowercased; "BookMyShow voucher" keeps its capitals. */
    private fun midSentence(row: BenefitRow): String =
        if (Format.isLounge(row.type) || row.type == BenefitType.FEE_WAIVER) row.title.replaceFirstChar(Char::lowercase) else row.title

    fun networkName(n: Network): String = when (n) {
        Network.VISA -> "Visa"
        Network.MASTERCARD -> "Mastercard"
        Network.RUPAY -> "RuPay"
        Network.AMEX -> "Amex"
        Network.DINERS -> "Diners Club"
    }

    /** The balance with how fresh it is (D46); never a correction (D47). */
    fun balance(b: BalanceEstimate, now: Instant): BalanceUi = BalanceUi(
        label = Format.balanceKind(b.anchor.kind),
        amount = Format.money(b.amount),
        provenance = Format.balanceProvenance(b.basis, b.eventsApplied, b.anchor.observedAt, now),
        estimated = b.basis == BalanceBasis.ESTIMATED,
    )

    /** [events] is null when the caller only needs the cards themselves; the rows then carry no [CardGlance]. */
    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        balances: List<BalanceEstimate>,
        now: Instant,
        today: LocalDate,
        events: List<Event>? = null,
        cycles: List<BillingCycleEstimate> = emptyList(),
        entitlements: EntitlementState? = null,
    ): CardsUiState {
        val names = Names(catalog, instruments)
        val balanceBy = balances.groupBy { it.anchor.instrumentId }
        fun row(i: Instrument): InstrumentRow {
            val b = balanceBy[i.id]?.minByOrNull { it.anchor.kind }
            val needs = i.isCard && i.productId == null && !i.archived
            val issuer = names.issuerName(i)
            val foundOn = Format.date(i.discoveredAt.atZone(INDIA).toLocalDate(), today)
            val subtitle = buildList {
                add(Format.instrumentKind(i.kind))
                issuer?.let(::add)
                if (needs) add("first seen $foundOn")
            }.joinToString(" · ")
            val product = names.product(i.productId)
            // Without a catalog the name already says only the kind; repeating it would read "Credit card / Credit card".
            val detail = when {
                product != null -> listOfNotNull(issuer, networkName(product.network)).joinToString(" · ")
                issuer != null && i.kind != InstrumentKind.BANK_ACCOUNT -> issuer
                else -> ""
            }
            val name = names.withEnding(i)
            return InstrumentRow(
                id = i.id,
                name = name,
                kind = i.kind,
                subtitle = subtitle,
                headline = b?.let { Format.balanceKind(it.anchor.kind) + " " + Format.money(it.amount) },
                needsMapping = needs,
                archived = i.archived,
                mappingOptions = if (needs) mappingOptions(i, catalog) else emptyList(),
                title = names.full(i),
                last4 = i.last4,
                issuer = issuer,
                detail = detail,
                balance = b?.let { balance(it, now) },
                foundOn = foundOn.takeIf { needs },
                foundCaption = if (needs) foundCaption(i, today) else null,
                glance = if (events != null && i.isCard && !needs && !i.archived) {
                    glance(i, names, catalog, events, cycles, entitlements?.entitlements.orEmpty(), b, today)
                } else null,
                productId = i.productId,
            )
        }
        val sorted = instruments.sortedWith(compareBy({ names.of(it) }, { it.id.value }))
        val live = sorted.filterNot { it.archived }
        val newly = live.filter { it.isCard && it.productId == null }.map(::row)
        val credit = live.filter { it.kind == InstrumentKind.CREDIT_CARD && it.productId != null }.map(::row)
        val debit = live.filter { it.kind == InstrumentKind.DEBIT_CARD && it.productId != null }.map(::row)
        val accounts = live.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.map(::row)
        return CardsUiState(
            loading = false,
            newlyDetected = newly,
            creditCards = credit,
            debitCards = debit,
            bankAccounts = accounts,
            archived = sorted.filter { it.archived }.map(::row),
            catalogReady = catalog != null,
            banks = banks(catalog),
            perks = catalog?.let { CardPerks(it, today) },
        )
    }
}

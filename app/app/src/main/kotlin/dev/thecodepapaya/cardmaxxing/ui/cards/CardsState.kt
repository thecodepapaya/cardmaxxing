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
import dev.thecodepapaya.cardmaxxing.core.domain.notInRupees
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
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
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CardBankSuggester
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CardSuggestion
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CurrentBankSenders
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import dev.thecodepapaya.cardmaxxing.ui.source.MAX_TYPED_NAME
import dev.thecodepapaya.cardmaxxing.ui.source.bankChoices
import dev.thecodepapaya.cardmaxxing.ui.source.instrumentKind
import dev.thecodepapaya.cardmaxxing.ui.source.nowListedOffers
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * One card the user can pick as theirs. [sameIssuer] options are listed first, under the bank's name: the cards of the
 * card's own bank, and the ones a "Now listed" row offers for it.
 */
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

    /** The phone already has this card ([name], with its digits); the sheet says so and offers to open it. */
    data class Already(val id: InstrumentId, val name: String, val last4: String) : AddOutcome
}

/**
 * A bank on the list, for "Which bank is it from?", with the cards the list has for it: none for a bank that is
 * listed by name only. [fullName] is also searched.
 */
@Immutable
data class AddCardBank(val issuerId: String, val name: String, val cards: List<ProductOption>, val fullName: String = name)

/** What the user said about a card the list does not have ("My card isn't listed"); [bank] only when it was asked. */
@Immutable
data class UnlistedAnswer(val cardName: String?, val bank: BankRef? = null)

/**
 * "Now listed": the one quiet row at the top of Cards, "We now list Northwind cards." ([found]) "Is yours one of
 * them?" ([ask]). [picker] is the card as "Which card is this?" needs it, with the cards on offer first.
 */
@Immutable
data class NowListedRow(val id: InstrumentId, val last4: String, val found: String, val ask: String, val picker: InstrumentRow) {
    /** The whole sentence, as ui-design.md words it. */
    val question: String get() = "$found $ask"
}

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
    /** "Found in your messages": shown where the bank would be while nobody has said which bank this card is from. */
    val senderCaption: String? = null,
    /** The user has said this card is not listed. */
    val unlisted: Boolean = false,
    /** The name on the card as the user typed it, to start "Name on the card" with. */
    val cardName: String? = null,
    /** The user named this card themselves; that name stays whatever else they say about it. */
    val nicknamed: Boolean = false,
    /** The bank is not known, so "Which bank is it from?" is asked first, with [banks] to pick from. */
    val askBank: Boolean = false,
    /** Every bank on the list, also to tell whether a bank name the user types is one of them. */
    val banks: List<AddCardBank> = emptyList(),
    /** The card was found in messages from [issuer]: the bank is suggested, and may be wrong (P76). */
    val fromBankMessages: Boolean = false,
    /** The one card of that bank that fits, picked beforehand; the user still confirms it. */
    val suggestedProduct: String? = null,
    /** Cards a "Now listed" row offers for this one; "None of these" is remembered for exactly these. */
    val offered: List<String> = emptyList(),
)

/**
 * Cards screen state. [catalogReady] is false until the first catalog download. Nothing waits for it but benefits: a
 * card can be added, and a found card answered, without it.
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
    /** Every bank on the list with its cards, for "Add a card"; empty until the list of cards has downloaded. */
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
    /** The list has gained a card that could be one the user said was not listed; never more than one row. */
    val nowListed: NowListedRow? = null,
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

    /** The card "Which card is this?" is open for: one that needs an answer, or the one "Now listed" asks about. */
    fun asking(id: String): InstrumentRow? = nowListed?.picker?.takeIf { it.id.value == id } ?: find(id)?.takeIf { it.needsMapping }
}

/** A name the user is typing, on one line and cut to the [MAX_TYPED_NAME] characters a name can have. */
internal fun typedNameInput(raw: String): String = Format.typedName(raw, MAX_TYPED_NAME)

object CardsPresenter {

    /**
     * Products for mapping a card: its bank's cards of its kind and the [offered] ones first (active before
     * discontinued), then the same kind elsewhere. Of its bank's, those that fit [suggestion] come before the rest.
     * Empty with no list of cards.
     */
    fun mappingOptions(i: Instrument, catalog: CatalogSnapshot?, offered: Set<String> = emptySet(), suggestion: CardSuggestion? = null): List<ProductOption> {
        if (!i.isCard || catalog == null) return emptyList()
        val wanted = if (i.kind == InstrumentKind.CREDIT_CARD) ProductKind.CREDIT else ProductKind.DEBIT
        val issuers = catalog.issuers.associateBy { it.id }
        val bank = suggestion?.issuerId ?: i.issuerId
        val lessLikely = suggestion?.others.orEmpty().mapTo(HashSet()) { it.id }
        fun near(p: Product) = (bank != null && p.issuerId == bank) || p.id in offered
        return catalog.products.filter { it.kind == wanted }
            .sortedWith(compareBy({ !near(it) }, { it.id in lessLikely }, { it.status != ProductStatus.ACTIVE }, { it.name }, { it.id }))
            .map { p ->
                val rest = productFacts(p)
                val detail = (listOfNotNull(issuers[p.issuerId]?.shortName) + rest).joinToString(" · ")
                ProductOption(p.id, p.shortName, detail, sameIssuer = near(p), shortDetail = rest.joinToString(" · "), kind = i.kind)
            }
    }

    private fun names(catalog: CatalogSnapshot?, instruments: List<Instrument>, bankSenders: () -> BankSenderList): Names =
        Names(catalog, instruments) { bankSenders().names[it] }

    private fun productFacts(p: Product): List<String> = listOfNotNull(
        Format.network(p.network),
        "works with UPI".takeIf { p.upiCapable },
        "no longer issued".takeIf { p.status == ProductStatus.DISCONTINUED },
    )

    /**
     * Every bank on the list, A to Z, with or without cards; a bank's credit cards come first, then active before
     * discontinued, then by name. Empty with no list of cards.
     */
    fun banks(catalog: CatalogSnapshot?): List<AddCardBank> {
        if (catalog == null) return emptyList()
        val byIssuer = catalog.products.groupBy { it.issuerId }
        return bankChoices(catalog).map { bank ->
            AddCardBank(
                bank.issuerId,
                bank.name,
                byIssuer[bank.issuerId].orEmpty()
                    .sortedWith(compareBy({ it.kind != ProductKind.CREDIT }, { it.status != ProductStatus.ACTIVE }, { it.name }, { it.id }))
                    .map { p ->
                        val kind = p.instrumentKind()
                        val facts = (listOf(Format.instrumentKind(kind)) + productFacts(p)).joinToString(" · ")
                        ProductOption(p.id, p.shortName, facts, sameIssuer = true, shortDetail = facts, kind = kind)
                    },
                fullName = bank.fullName,
            )
        }
    }

    /**
     * A card as the "Which card is this?" sheet needs it, whether or not one was chosen before. The sheet always has
     * an answer, with no cards to pick from and with no list at all, so this is null only for a bank account.
     * [offered] are the cards a "Now listed" row asks about.
     */
    fun pickerRow(
        i: Instrument,
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        today: LocalDate,
        offered: List<String> = emptyList(),
        network: Network? = null,
        bankSenders: () -> BankSenderList = { CurrentBankSenders.shared.list },
    ): InstrumentRow? {
        if (!i.isCard) return null
        val names = names(catalog, instruments, bankSenders)
        val suggestion = CardBankSuggester.of(i, catalog, bankSenders, network)
        val bank = names.bankName(i) ?: suggestion?.bankName
        val needs = names.needsAnswer(i)
        return InstrumentRow(
            id = i.id,
            name = names.withEnding(i),
            kind = i.kind,
            subtitle = "",
            headline = null,
            needsMapping = needs,
            archived = i.archived,
            mappingOptions = mappingOptions(i, catalog, offered.toSet(), suggestion),
            title = names.full(i),
            last4 = names.ending(i),
            issuer = bank,
            foundCaption = if (needs) foundCaption(i, today) else null,
            productId = i.productId?.takeIf { names.product(it) != null },
            senderCaption = names.senderCaption(i),
            unlisted = i.unlisted,
            cardName = i.cardName,
            nicknamed = !i.nickname.isNullOrBlank(),
            askBank = bank == null,
            banks = banks(catalog),
            fromBankMessages = suggestion?.fromSender == true && offered.isEmpty(),
            suggestedProduct = suggestion?.only?.id?.takeIf { needs },
            offered = offered,
        )
    }

    /** The one "Now listed" row: the card found most recently that the list may now have. */
    private fun nowListed(catalog: CatalogSnapshot?, instruments: List<Instrument>, today: LocalDate, bankSenders: () -> BankSenderList): NowListedRow? {
        val offer = nowListedOffers(instruments, catalog).firstOrNull() ?: return null
        val picker = pickerRow(offer.card, catalog, instruments, today, offer.products.map { it.id }, bankSenders = bankSenders) ?: return null
        return NowListedRow(offer.card.id, offer.card.last4, Format.nowListed(offer.bank?.shortName), Format.NOW_LISTED_ASK, picker)
    }

    /** What was spent on card [id] in [w]: [rupees], or the one foreign amount when that is all there is ("USD 25.00"), never a "₹0" beside it. */
    private fun spentText(rupees: Paise, id: InstrumentId, events: List<Event>, w: DateWindow?, today: LocalDate): String {
        val foreign = if (rupees.value == 0L && w != null) notInRupees(events.filter { Ledger.inWindow(it, id, w, today) }) else emptyList()
        return foreign.singleOrNull()?.takeIf { it.hundredths > 0 }?.let(Format::money) ?: Format.money(rupees)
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
                    if (amount != null) bill = "Expected bill ≈\u00A0${Format.money(amount)}, due ${Format.date(due.dueDate, today)}"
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
                else spend = spentText(it.unbilledSpend, i.id, events, it.unbilledWindow, today) + " spent since last bill"
            }
        }
        if (spend == null && !spendInBill) spend = Ledger.month(today).let { spentText(Ledger.totals(events, i.id, it, today).net, i.id, events, it, today) } + " spent this month"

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
        // A card the list does not have gives nothing we know of: its bill, spending and limit are the whole glance.
        val listed = names.product(i.productId) != null
        return CardGlance(bill, urgency, spend, limit, benefit.takeIf { listed }, benefitReady = listed && ready != null).trimmed()
    }

    /** A benefit's title inside a sentence. Only our own wording is lowercased; "BookMyShow voucher" keeps its capitals. */
    private fun midSentence(row: BenefitRow): String =
        if (Format.isLounge(row.type) || row.type == BenefitType.FEE_WAIVER) row.title.replaceFirstChar(Char::lowercase) else row.title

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
        /** The network a card's messages state (UiSource.statedNetworks). */
        networks: Map<InstrumentId, Network> = emptyMap(),
        /** The banks' headers and names the app ships (D104); asked only for a card whose bank the catalog does not have. */
        bankSenders: () -> BankSenderList = { CurrentBankSenders.shared.list },
    ): CardsUiState {
        val names = names(catalog, instruments, bankSenders)
        val allBanks = banks(catalog)
        val balanceBy = balances.groupBy { it.anchor.instrumentId }
        fun row(i: Instrument): InstrumentRow {
            val b = balanceBy[i.id]?.minByOrNull { it.anchor.kind }
            val needs = names.needsAnswer(i)
            val suggestion = if (needs) CardBankSuggester.of(i, catalog, bankSenders, networks[i.id]) else null
            val issuer = names.bankName(i) ?: suggestion?.bankName
            val sender = names.senderCaption(i)
            val foundOn = Format.date(i.discoveredAt.atZone(INDIA).toLocalDate(), today)
            val subtitle = buildList {
                add(Format.instrumentKind(i.kind))
                issuer?.let(::add)
                if (needs) add("first seen $foundOn")
            }.joinToString(" · ")
            val product = names.product(i.productId)
            // Without a catalog the name already says only the kind; repeating it would read "Credit card / Credit card".
            val detail = when {
                product != null -> listOfNotNull(issuer, Format.network(product.network)).joinToString(" · ")
                i.kind == InstrumentKind.BANK_ACCOUNT -> ""
                issuer != null -> listOfNotNull(issuer, i.network?.let(Format::network)).joinToString(" · ")
                else -> listOfNotNull(sender, i.network?.let(Format::network)).joinToString(" · ")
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
                mappingOptions = if (needs) mappingOptions(i, catalog, suggestion = suggestion) else emptyList(),
                title = names.full(i),
                last4 = names.ending(i),
                issuer = issuer,
                detail = detail,
                balance = b?.let { balance(it, now) },
                foundOn = foundOn.takeIf { needs },
                foundCaption = if (needs) foundCaption(i, today) else null,
                glance = if (events != null && i.isCard && !needs && !i.archived) {
                    glance(i, names, catalog, events, cycles, entitlements?.entitlements.orEmpty(), b, today)
                } else null,
                productId = i.productId?.takeIf { product != null },
                senderCaption = sender,
                unlisted = i.unlisted,
                cardName = i.cardName,
                nicknamed = !i.nickname.isNullOrBlank(),
                askBank = i.isCard && issuer == null,
                banks = if (needs) allBanks else emptyList(),
                fromBankMessages = suggestion?.fromSender == true,
                suggestedProduct = suggestion?.only?.id,
            )
        }
        val sorted = instruments.sortedWith(compareBy({ names.of(it) }, { it.id.value }))
        val live = sorted.filterNot { it.archived }
        // One rule (ui-design.md "Cards layout"): only a card that still needs an answer is "new". Every other card,
        // listed or not, sits under its kind.
        val newly = live.filter(names::needsAnswer).map(::row)
        val credit = live.filter { it.kind == InstrumentKind.CREDIT_CARD && !names.needsAnswer(it) }.map(::row)
        val debit = live.filter { it.kind == InstrumentKind.DEBIT_CARD && !names.needsAnswer(it) }.map(::row)
        val accounts = live.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.map(::row)
        return CardsUiState(
            loading = false,
            newlyDetected = newly,
            creditCards = credit,
            debitCards = debit,
            bankAccounts = accounts,
            archived = sorted.filter { it.archived }.map(::row),
            catalogReady = catalog != null,
            banks = allBanks,
            perks = catalog?.let { CardPerks(it, today) },
            nowListed = nowListed(catalog, instruments, today, bankSenders),
        )
    }
}

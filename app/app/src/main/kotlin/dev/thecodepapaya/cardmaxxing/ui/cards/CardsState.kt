package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRow
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitStage
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.DueUrgency
import dev.thecodepapaya.cardmaxxing.ui.common.Bills
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.MoneyAbroad
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.balanceAbroad
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.domain.SameCard
import dev.thecodepapaya.cardmaxxing.core.domain.estimatedNet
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
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CardBankSuggester
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CardSuggestion
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KnownBanks
import dev.thecodepapaya.cardmaxxing.ui.source.CardEvidence
import dev.thecodepapaya.cardmaxxing.ui.source.MAX_TYPED_NAME
import dev.thecodepapaya.cardmaxxing.ui.source.instrumentKind
import dev.thecodepapaya.cardmaxxing.ui.source.nowListedOffers
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One card of the list the user can pick as theirs. [facts] is its network and what sets it apart, "RuPay · works with UPI". */
@Immutable
data class ProductOption(
    val productId: String,
    val name: String,
    val kind: InstrumentKind,
    val bank: String,
    val facts: String,
) {
    /** What a search looks in, made once ([searchable]). */
    internal val searchText: String by lazy(LazyThreadSafetyMode.PUBLICATION) { searchable("$name $bankAndFacts") }

    /** "Credit card · RuPay", where cards of both kinds are listed. */
    val kindAndFacts: String get() = Format.instrumentKind(kind) + " · " + facts

    /** "Northwind · RuPay", where cards of several banks are listed. */
    val bankAndFacts: String get() = "$bank · $facts"
}

/**
 * A balance as the Cards list shows it (D46, D47): the figure, what kind it is, and where it came from. An estimate
 * carries `≈` (drawn by MoneyText) and says so in [provenance]. Re-anchoring is never marked.
 */
@Immutable
data class BalanceUi(
    /** "Available limit", "Available balance", "Outstanding"; a wallet's "Balance as of 12 Dec". */
    val label: String,
    /** `Format.money` string, without the `≈`. */
    val amount: String,
    /** "Updated 3 days ago" or "Last bank update yesterday"; null for a wallet, whose [label] says the day. */
    val provenance: String?,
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
 * A bank the app knows, for "Which bank is it from?", with the cards the list has for it: none for a bank known by name
 * only. [fullName] is also searched.
 */
@Immutable
data class AddCardBank(val issuerId: String, val name: String, val cards: List<ProductOption>, val fullName: String = name) {
    internal val searchText: String by lazy(LazyThreadSafetyMode.PUBLICATION) { searchable("$name $fullName") }
}

/**
 * The answer to "Which card is this?": card [productId] of the list, or, when that is null, a [kind] card of bank
 * [issuerId] that the list does not have. [mergeWith] is the card the user agreed to make this one with (D114).
 */
@Immutable
data class CardAnswer(val issuerId: String, val kind: InstrumentKind, val productId: String?, val mergeWith: InstrumentId? = null) {
    companion object {
        /** Survives a configuration change while the sheet slides away. */
        val Saver: Saver<CardAnswer?, Any> = listSaver(
            save = { a -> a?.let { listOf(it.issuerId, it.kind.name, it.productId, it.mergeWith?.value) } ?: emptyList() },
            restore = { (issuer, kind, product, with) -> CardAnswer(issuer!!, InstrumentKind.valueOf(kind!!), product, with?.let(::InstrumentId)) },
        )
    }
}

/**
 * An answer that was not saved: by then it would have made card [id] one with another that nobody had asked about, one
 * found while the sheet was closing for example. "Which card is this?" opens again on that question.
 */
@Immutable
data class AskAgain(val id: InstrumentId, val answer: CardAnswer)

/** Another [card] on the phone with the digits of the one asked about, and how its list names it. */
@Immutable
data class SameDigitsCard(val card: Instrument, val name: String)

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
    /** Null where the figures were not asked for (bank accounts, wallets, sheets). */
    val glance: CardGlance? = null,
    /** The product already chosen for this card, preselected when the user changes it. */
    val productId: String? = null,
    /** "Found in your messages": shown where the bank would be while nobody has said which bank this card is from. */
    val senderCaption: String? = null,
    /** The user has said this card is not listed. */
    val unlisted: Boolean = false,
    /** What the user calls the card; it stays whatever the card turns out to be. */
    val nickname: String? = null,
    /** The name on the card as the user typed it. */
    val cardName: String? = null,
    /** The issuer id of [issuer]; null while the bank is not known, and "Which bank is it from?" is asked first. */
    val bankId: String? = null,
    /** Every bank the app knows, with its cards; set for a card that asks. */
    val banks: List<AddCardBank> = emptyList(),
    /** The card was found in messages from [issuer]: the bank is suggested, and may be wrong (P76). */
    val fromBankMessages: Boolean = false,
    /** The one card of that bank that fits, picked beforehand; the user still confirms it. */
    val suggestedProduct: String? = null,
    /** The products to list first among their bank's: those a "Now listed" row offers, or on the network the messages state. */
    val likely: List<String> = emptyList(),
    /** Credit or debit is only the phone's reading of the messages, so the other kind can be shown too. */
    val kindGuessed: Boolean = false,
    /** What its bank's messages call the account; null for most, and for every card. */
    val accountKind: AccountKind? = null,
    /** "AED": what the money is in, on a row of another country that shows no amount in it. */
    val currency: String? = null,
    /** The cards an answer could make this one with. */
    val sameDigits: List<SameDigitsCard> = emptyList(),
) {
    /** The cards of [bank] this one can be, of [kind], the [likely] ones first. */
    fun cardsOf(bank: AddCardBank, kind: InstrumentKind = this.kind): List<ProductOption> =
        bank.cards.filter { it.kind == kind }.sortedBy { it.productId !in likely }

    /** The card [answer] would make this one with, for good; null when it stays a card of its own. */
    fun becomesOneWith(answer: CardAnswer): SameDigitsCard? =
        SameCard.of(sameDigits.map { it.card }, answer.issuerId, answer.kind)?.let { same -> sameDigits.first { it.card.id == same.id } }
}

/**
 * Cards screen state.
 */
@Immutable
data class CardsUiState(
    val loading: Boolean = true,
    val newlyDetected: List<InstrumentRow> = emptyList(),
    val creditCards: List<InstrumentRow> = emptyList(),
    val debitCards: List<InstrumentRow> = emptyList(),
    val bankAccounts: List<InstrumentRow> = emptyList(),
    val wallets: List<InstrumentRow> = emptyList(),
    /** Cards and accounts of banks in other countries (P104). */
    val abroad: List<InstrumentRow> = emptyList(),
    val archived: List<InstrumentRow> = emptyList(),
    /** Loading the data failed; the screen offers a retry. Nothing on the phone is lost. */
    val error: Boolean = false,
    /** Every bank the app knows with its cards, for "Add a card". */
    val banks: List<AddCardBank> = emptyList(),
    /** What each card in [banks] and in the pickers gives; null while loading. */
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
    /** Set until the screen has opened the question again. */
    val askAgain: AskAgain? = null,
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    /** [message] reports a failure: the screen plays the reject haptic instead of confirm. */
    val messageFailed: Boolean = false,
) {
    /** No instruments at all, hidden ones included. */
    val isEmpty: Boolean
        get() = newlyDetected.isEmpty() && creditCards.isEmpty() && debitCards.isEmpty() && bankAccounts.isEmpty() && wallets.isEmpty() && abroad.isEmpty() && archived.isEmpty()

    /** Every row by id, for the mapping sheet to find its card after a recomposition or a configuration change. */
    fun find(id: String): InstrumentRow? =
        newlyDetected.firstOrNull { it.id.value == id }
            ?: creditCards.firstOrNull { it.id.value == id }
            ?: debitCards.firstOrNull { it.id.value == id }
            ?: bankAccounts.firstOrNull { it.id.value == id }
            ?: wallets.firstOrNull { it.id.value == id }
            ?: abroad.firstOrNull { it.id.value == id }
            ?: archived.firstOrNull { it.id.value == id }

    /** The card "Which card is this?" is open for: one that needs an answer, or the one "Now listed" asks about. */
    fun asking(id: String): InstrumentRow? = nowListed?.picker?.takeIf { it.id.value == id } ?: find(id)?.takeIf { it.needsMapping }
}

/** A name the user is typing, on one line and cut to the [MAX_TYPED_NAME] characters a name can have. */
internal fun typedNameInput(raw: String): String = Format.typedName(raw, MAX_TYPED_NAME)

object CardsPresenter {

    private fun names(catalog: CatalogSnapshot, instruments: List<Instrument>, bankSenders: () -> BankSenderList): Names =
        Names(catalog, instruments) { bankSenders().names[it] }

    private fun productFacts(p: Product): List<String> = listOfNotNull(
        Format.network(p.network),
        "works with UPI".takeIf { p.upiCapable },
        "no longer issued".takeIf { p.status == ProductStatus.DISCONTINUED },
    )

    /** The last [banks], with what they were made from: neither changes between most updates of a screen. */
    private class Made(val catalog: CatalogSnapshot, val bankSenders: BankSenderList, val banks: List<AddCardBank>)

    @Volatile private var made: Made? = null

    /** Every bank the app knows ([KnownBanks]) with its cards as rows. Made once for a list of cards, however often a screen asks. */
    fun banks(catalog: CatalogSnapshot, bankSenders: BankSenderList): List<AddCardBank> {
        made?.let { if (it.catalog === catalog && it.bankSenders === bankSenders) return it.banks }
        return makeBanks(catalog, bankSenders).also { made = Made(catalog, bankSenders, it) }
    }

    private fun makeBanks(catalog: CatalogSnapshot, bankSenders: BankSenderList): List<AddCardBank> = KnownBanks.of(catalog, bankSenders).map { bank ->
        AddCardBank(
            bank.issuerId,
            bank.name,
            bank.cards.map { ProductOption(it.id, it.shortName, it.instrumentKind(), bank.name, productFacts(it).joinToString(" · ")) },
            fullName = bank.fullName,
        )
    }

    /** What "Which card is this?" needs to know of card [i] besides the row it opens from. [offered] are the cards a "Now listed" row asks about. */
    private fun InstrumentRow.asking(
        i: Instrument, names: Names, instruments: List<Instrument>, banks: List<AddCardBank>, suggestion: CardSuggestion?, evidence: CardEvidence?,
        offered: List<String> = emptyList(),
    ): InstrumentRow = copy(
        bankId = suggestion?.issuerId,
        banks = banks,
        fromBankMessages = suggestion?.fromSender == true && offered.isEmpty(),
        suggestedProduct = suggestion?.only?.id?.takeIf { needsMapping },
        likely = offered.ifEmpty { if (suggestion?.others.isNullOrEmpty()) emptyList() else suggestion.fits.map { it.id } },
        kindGuessed = evidence?.kindGuessed == true,
        sameDigits = SameCard.candidates(i, instruments).map { SameDigitsCard(it, names.withEnding(it)) },
    )

    /**
     * A card as the "Which card is this?" sheet needs it, whether or not one was chosen before. The sheet always has
     * an answer, with no cards to pick from and with no list at all, so this is null only for a bank account or a wallet.
     * [offered] are the cards a "Now listed" row asks about.
     */
    fun pickerRow(
        i: Instrument,
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        today: LocalDate,
        offered: List<String> = emptyList(),
        evidence: CardEvidence? = null,
        bankSenders: () -> BankSenderList = { CurrentPack.shared.pack.bankSenders },
    ): InstrumentRow? {
        if (!i.isCard) return null
        val names = names(catalog, instruments, bankSenders)
        val suggestion = CardBankSuggester.of(i, catalog, bankSenders, evidence?.network)
        val needs = names.needsAnswer(i)
        return InstrumentRow(
            id = i.id,
            name = names.withEnding(i),
            kind = i.kind,
            subtitle = "",
            headline = null,
            needsMapping = needs,
            archived = i.archived,
            title = names.full(i),
            last4 = names.ending(i),
            // What a sender spells is no bank of the list to start from.
            issuer = names.bankName(i).takeUnless { i.isAbroad } ?: suggestion?.bankName,
            foundCaption = if (needs) foundCaption(i, today) else null,
            productId = i.productId?.takeIf { names.product(it) != null },
            senderCaption = names.senderCaption(i),
            unlisted = i.unlisted,
            nickname = i.nickname?.takeIf { it.isNotBlank() },
            cardName = i.cardName,
        ).asking(i, names, instruments, banks(catalog, bankSenders()), suggestion, evidence, offered)
    }

    /** The one "Now listed" row: the card found most recently that the list may now have. */
    private fun nowListed(catalog: CatalogSnapshot, instruments: List<Instrument>, today: LocalDate, bankSenders: () -> BankSenderList): NowListedRow? {
        val offer = nowListedOffers(instruments, catalog).firstOrNull() ?: return null
        val picker = pickerRow(offer.card, catalog, instruments, today, offer.products.map { it.id }, bankSenders = bankSenders) ?: return null
        return NowListedRow(offer.card.id, offer.card.last4, Format.nowListed(offer.bank.shortName), Format.NOW_LISTED_ASK, picker)
    }

    /**
     * What was spent on card [id] in [w]: [rupees], `≈` when some of it is estimated, or the one foreign amount when that is all
     * there is ("USD 25.00"), never a "₹0" beside it.
     */
    private fun spentText(rupees: Paise, id: InstrumentId, events: List<Event>, w: DateWindow?, today: LocalDate): String {
        val spent = w?.let { events.filter { e -> Ledger.inWindow(e, id, it, today) } }.orEmpty()
        if (estimatedNet(spent) != null) return Format.estimated(rupees)
        val foreign = if (rupees.value == 0L) notInRupees(spent) else emptyList()
        return foreign.singleOrNull()?.takeIf { it.hundredths > 0 }?.let(Format::money) ?: Format.money(rupees)
    }

    private fun foundCaption(i: Instrument, today: LocalDate): String =
        "First seen in an SMS on " + Format.date(i.discoveredAt.atZone(INDIA).toLocalDate(), today)

    /** The card's few lines for the list: its bill, what was spent, and the best thing it gives now. */
    private fun glance(
        i: Instrument,
        names: Names,
        catalog: CatalogSnapshot,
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

        val rules = catalog.benefitRules.associateBy { it.id }
        val rows = entitlements.filter { it.instrumentId == i.id }
            .map { CardDetailPresenter.benefitRow(it, rules[it.ruleId]?.title ?: Format.benefitType(it.benefitType), today, rules[it.ruleId]) }
        val ready = rows.filter { it.stage == BenefitStage.NOW && (it.unlimited || (it.count ?: 0) > 0) }.maxByOrNull { if (it.unlimited) Int.MAX_VALUE else it.count ?: 0 }
        val close = rows.filter { it.stage == BenefitStage.CLOSE }.maxByOrNull { it.gate?.fraction ?: 0f }
        val benefit = when {
            ready != null -> {
                val n = ready.count ?: 0
                // One line on a narrow phone: "domestic lounge" can only be an airport's.
                val noun = Format.benefitNoun(ready.type, if (ready.unlimited) 0 else n).replace("domestic airport lounge", "domestic lounge")
                when {
                    ready.unlimited -> "${Format.UNLIMITED} $noun"
                    Format.benefitKind(ready.type) == null -> "$n left: ${ready.title}"
                    else -> "$n $noun left"
                }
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
        if (row.title == Format.benefitKind(row.type) || row.type == BenefitType.FEE_WAIVER) row.title.replaceFirstChar(Char::lowercase) else row.title

    /** The balance with how fresh it is (D46); never a correction (D47). */
    fun balance(b: BalanceEstimate, now: Instant, wallet: Boolean = false): BalanceUi = BalanceUi(
        label = if (wallet) Format.walletBalance(b.anchor.observedAt, now.atZone(INDIA).toLocalDate()) else Format.balanceKind(b.anchor.kind),
        amount = Format.money(b.amount),
        provenance = if (wallet) null else Format.balanceProvenance(b.basis, b.eventsApplied, b.anchor.observedAt, now),
        estimated = b.basis == BalanceBasis.ESTIMATED,
    )

    /** [events] is null when the caller only needs the cards themselves; the rows then carry no [CardGlance]. */
    fun build(
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        balances: List<BalanceEstimate>,
        now: Instant,
        today: LocalDate,
        events: List<Event>? = null,
        cycles: List<BillingCycleEstimate> = emptyList(),
        entitlements: EntitlementState? = null,
        /** What the cards' messages say of them (UiSource.cardEvidence). */
        evidence: Map<InstrumentId, CardEvidence> = emptyMap(),
        /** The banks' headers and names the app ships (D104). */
        bankSenders: () -> BankSenderList = { CurrentPack.shared.pack.bankSenders },
    ): CardsUiState {
        val names = names(catalog, instruments, bankSenders)
        val allBanks = banks(catalog, bankSenders())
        val balanceBy = balances.groupBy { it.anchor.instrumentId }
        fun row(i: Instrument): InstrumentRow {
            val b = balanceBy[i.id]?.minByOrNull { it.anchor.kind }
            val needs = names.needsAnswer(i)
            val suggestion = if (needs) CardBankSuggester.of(i, catalog, bankSenders, evidence[i.id]?.network) else null
            val issuer = names.bankName(i) ?: suggestion?.bankName
            val sender = names.senderCaption(i)
            val foundOn = Format.date(i.discoveredAt.atZone(INDIA).toLocalDate(), today)
            val subtitle = buildList {
                add(Format.instrumentKind(i.kind))
                issuer?.let(::add)
                if (needs) add("first seen $foundOn")
            }.joinToString(" · ")
            val product = names.product(i.productId)
            val away = i.away
            val quiet = if (away != null && events != null) MoneyAbroad.quietSince(i, events, today) else null
            val abroadBalance = if (i.archived) null else balanceAbroad(i, names, now)
            // Without a catalog the name already says only the kind; repeating it would read "Credit card / Credit card".
            val detail = when {
                away != null -> quiet ?: if (events == null || i.archived) "" else MoneyAbroad.spentThisMonth(away, i.id, events, today).first + " spent this month"
                product != null -> listOfNotNull(issuer, Format.network(product.network)).joinToString(" · ")
                !i.isCard -> ""
                issuer != null -> listOfNotNull(issuer, i.network?.let(Format::network)).joinToString(" · ")
                else -> listOfNotNull(sender, i.network?.let(Format::network)).joinToString(" · ")
            }
            val name = names.withEnding(i)
            val row = InstrumentRow(
                id = i.id,
                name = name,
                kind = i.kind,
                subtitle = subtitle,
                headline = abroadBalance?.let { it.label + " " + it.amount } ?: b?.let { Format.balanceKind(it.anchor.kind) + " " + Format.money(it.amount) },
                needsMapping = needs,
                archived = i.archived,
                title = names.full(i),
                last4 = names.ending(i),
                issuer = issuer,
                detail = detail,
                balance = if (away != null) abroadBalance?.let { BalanceUi(it.label, it.amount, quiet ?: it.provenance, estimated = false) } else b?.let { balance(it, now, i.isWallet) },
                foundOn = foundOn.takeIf { needs },
                foundCaption = if (needs) foundCaption(i, today) else null,
                glance = if (events != null && i.isCard && !needs && !i.archived && away == null) {
                    glance(i, names, catalog, events, cycles, entitlements?.entitlements.orEmpty(), b, today)
                } else null,
                productId = i.productId?.takeIf { product != null },
                senderCaption = sender,
                unlisted = i.unlisted,
                nickname = i.nickname?.takeIf { it.isNotBlank() },
                cardName = i.cardName,
                accountKind = i.accountKind,
                currency = away?.currency?.takeIf { abroadBalance == null && it !in detail },
            )
            return if (needs) row.asking(i, names, instruments, allBanks, suggestion, evidence[i.id]) else row
        }
        val sorted = instruments.sortedWith(compareBy({ names.of(it) }, { it.id.value }))
        val (abroad, live) = sorted.filterNot { it.archived }.partition { it.isAbroad }
        // One rule (ui-design.md "Cards layout"): only a card that still needs an answer is "new". Every other card,
        // listed or not, sits under its kind.
        val newly = live.filter(names::needsAnswer).map(::row)
        val credit = live.filter { it.kind == InstrumentKind.CREDIT_CARD && !names.needsAnswer(it) }.map(::row)
        val debit = live.filter { it.kind == InstrumentKind.DEBIT_CARD && !names.needsAnswer(it) }.map(::row)
        val accounts = live.filter { it.isAccount }.map(::row)
        val wallets = live.filter { it.isWallet }.map(::row)
        return CardsUiState(
            loading = false,
            newlyDetected = newly,
            creditCards = credit,
            debitCards = debit,
            bankAccounts = accounts,
            wallets = wallets,
            abroad = abroad.map(::row),
            archived = sorted.filter { it.archived }.map(::row),
            banks = allBanks,
            perks = CardPerks(catalog, today),
            nowListed = nowListed(catalog, instruments, today, bankSenders),
        )
    }
}

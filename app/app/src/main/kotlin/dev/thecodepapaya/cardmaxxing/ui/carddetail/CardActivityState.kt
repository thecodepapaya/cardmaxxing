package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import java.time.LocalDate
import java.time.YearMonth

/** What happened in one month, newest first. */
@Immutable
data class ActivityMonth(val key: String, val label: String, val rows: List<TxnRow>)

@Immutable
data class CardActivityUiState(
    val loading: Boolean = true,
    val error: Boolean = false,
    /** The card is gone from the phone. */
    val notFound: Boolean = false,
    /** Which card, account or wallet, with its ending. */
    val name: String = "",
    /** What the bank's messages call the account; null for most, and for every card. */
    val accountKind: AccountKind? = null,
    /** Newest month first; a month with nothing in it is left out. */
    val months: List<ActivityMonth> = emptyList(),
    /** Some row is money moved to the user's own, so the list says that it can be tapped. */
    val hasOwnMoves: Boolean = false,
    val message: String? = null,
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    val messageFailed: Boolean = false,
    /** The payment [message] is about, as it was before the user's answer, for its "Undo". */
    val undoMove: OwnMove? = null,
)

/** "All activity" of one card, account or wallet: the rows of [CardDetailPresenter.activity], all of them, by month. */
object CardActivityPresenter {
    fun build(
        id: InstrumentId,
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        events: List<Event>,
        today: LocalDate,
        bankSenders: () -> BankSenderList = { CurrentPack.shared.pack.bankSenders },
    ): CardActivityUiState {
        val names = Names(catalog, instruments) { bankSenders().names[it] }
        val i = names.instrument(id) ?: return CardActivityUiState(loading = false, notFound = true)
        val months = CardDetailPresenter.activity(events, id, names, today)
            .groupBy({ (e, _) -> YearMonth.from(e.occurredAt.indiaDate()) }) { (_, row) -> row }
            .map { (month, rows) -> ActivityMonth(month.toString(), Format.month(month, today), rows) }
        return CardActivityUiState(
            loading = false,
            name = names.withEnding(i),
            accountKind = i.accountKind,
            months = months,
            hasOwnMoves = months.any { m -> m.rows.any { it.move?.saidSpend == false } },
        )
    }
}

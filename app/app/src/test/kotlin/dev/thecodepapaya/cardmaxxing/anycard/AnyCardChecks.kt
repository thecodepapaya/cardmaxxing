package dev.thecodepapaya.cardmaxxing.anycard

import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.DueReminder
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import java.lang.reflect.Modifier
import java.time.LocalDate

// The properties the owner asked for ("any bank and any card"), as checks over one phone and the generated world its
// messages came from. Each returns what is wrong, as sentences a person can act on, and an empty list when it holds.

/** How a generated bank's cards must be filed. */
enum class Filing {
    /** Under `sender:<KEY>`, one of the bank's own keys: nobody has listed the bank. */
    BY_SENDER,

    /** Under the bank's catalog issuer id. */
    BY_LISTED_BANK,
}

/** The instrument of [card] on the phone: the cards and accounts with its kind and digits. */
fun List<Instrument>.of(card: GenCard): List<Instrument> = filter { it.kind == card.kind && it.last4 == card.digits }

/** The instruments with [card]'s digits whatever their kind: a card added by hand may have been called the other kind. */
fun List<Instrument>.withDigitsOf(card: GenCard): List<Instrument> = filter { it.last4 == card.digits }

/**
 * What [kept] must have left in the database, and nothing else: every message stored once under its sender key and
 * read by the structural rules (or, held for want of a second message from its sender, not read), one card per ending filed as [filing] says, every spend, refund, payment, bill, due
 * date and balance on its own card, nothing from any other message, and nothing sent anywhere.
 */
suspend fun AnyCardPhone.ledgerProblems(world: GenWorld, kept: List<GenMessage>, filing: Filing, expectLearned: Set<String>? = null): List<String> {
    val problems = mutableListOf<String>()
    val raws = data.rawSms.getAll()
    val instruments = data.instruments.getAll()
    val events = data.events.getAll()

    // Messages: exactly the kept ones.
    val held = (kept as? Kept)?.held.orEmpty()
    val wantRaw = (kept + held).associateBy { Triple(it.header, it.body, it.at) }
    val gotRaw = raws.associateBy { Triple(it.senderHeader, it.body, it.receivedAt) }
    // A sender that counts on none of the cards it wrote about (a second header of a bank nobody listed) is not asked about:
    // what no rule reads of it is not kept, from when that is known.
    val reporters = screens().reporters.values.flatten().groupBy { it.senderKey }
    val dropped = kept.filterTo(HashSet()) { m ->
        m.effect == Effect.KeptUnread && Triple(m.header, m.body, m.at) !in gotRaw && reporters[m.key]?.none { it.counts } == true
    }
    (wantRaw.keys - gotRaw.keys).filter { wantRaw.getValue(it) !in dropped }.forEach { problems += "not stored (${wantRaw.getValue(it).what}): ${it.first} | ${it.second}" }
    (gotRaw.keys - wantRaw.keys).forEach { k ->
        val why = world.messages.firstOrNull { it.header == k.first && it.body == k.second }?.what ?: "not from this world"
        problems += "stored but must not be ($why): ${k.first} | ${k.second}"
    }
    for ((k, m) in wantRaw) {
        val raw = gotRaw[k] ?: continue
        if (raw.senderKey != m.key) problems += "stored under key ${raw.senderKey}, not ${m.key}: ${m.body}"
        val derived = events.filter { (it.source as? EventSource.Sms)?.rawSmsId == raw.id }
        if (m in held) {
            if (raw.status != ParseStatus.PENDING || derived.isNotEmpty()) problems += "a held ${m.what} was used (${raw.status}): ${m.body}"
            continue
        }
        if (m.effect == Effect.KeptUnread) {
            if (raw.status == ParseStatus.PARSED || derived.isNotEmpty()) problems += "a ${m.what} was read as ${derived.map { it::class.simpleName }}: ${m.body}"
            continue
        }
        if (raw.status != ParseStatus.PARSED || raw.parsedBy != ParsedBy.STRUCTURAL) {
            val reason = data.reviewQueue.get(raw.id)?.reason
            problems += "not read (${m.what}; status ${raw.status}, by ${raw.parsedBy}, review $reason): ${m.header} | ${m.body}"
            continue
        }
        val event = derived.singleOrNull()
        if (event == null) {
            problems += "${derived.size} events from one ${m.what}: ${m.body}"
            continue
        }
        val card = m.card!!
        val on = instruments.firstOrNull { it.id == event.instrumentId }
        if (on == null || on.last4 != card.digits) problems += "the ${m.what} of $card is on ${on?.kind} ${on?.last4}: ${m.body}"
        val right = when (val want = m.effect!!) {
            is Effect.Spend -> event is Spend && event.amount == want.amount
            is Effect.Refund -> event is Refund && event.amount == want.amount
            is Effect.Payment -> event is PaymentReceived && event.amount == want.amount
            is Effect.Statement -> event is StatementGenerated && event.totalDue == want.totalDue && event.minimumDue == want.minimumDue &&
                event.dueDate == want.dueDate && event.statementDate == want.statementDate
            is Effect.Due -> event is DueReminder && event.dueDate == want.dueDate && event.totalDue == want.totalDue
            Effect.Balance -> event is BalanceUpdate
            Effect.KeptUnread -> true
        }
        if (!right) problems += "a ${m.what} was read as $event, want ${m.effect}: ${m.body}"
    }
    val known = raws.mapTo(HashSet()) { it.id }
    events.filter { (it.source as? EventSource.Sms)?.rawSmsId !in known }.forEach { problems += "an event with no stored message: $it" }

    // Cards: one per ending that a read message named, filed where the bank is.
    val seen = kept.filter { it.effect != Effect.KeptUnread }.mapNotNullTo(LinkedHashSet()) { it.card }
    for (card in world.cards) {
        val found = instruments.withDigitsOf(card)
        if (card !in seen) {
            if (found.isNotEmpty()) problems += "a card nothing was read about: $card -> $found"
            continue
        }
        if (found.size != 1) {
            problems += "$card: ${found.size} cards with its digits: ${found.map { "${it.id.value} ${it.issuerId}" }}"
            continue
        }
        val i = found.single()
        if (i.kind != card.kind) problems += "$card is filed as ${i.kind}"
        val filed = when (filing) {
            Filing.BY_SENDER -> IssuerKeys.senderOf(i.issuerId) in card.bank.keys
            Filing.BY_LISTED_BANK -> i.issuerId == card.bank.issuerId
        }
        if (!filed) problems += "$card is filed under ${i.issuerId} ($filing, bank ${card.bank})"
    }
    val digits = world.cards.mapTo(HashSet()) { it.digits }
    instruments.filter { it.last4 !in digits }.forEach { problems += "a card from nowhere: ${it.id.value}" }

    // Senders: learned from transactions only, and none of the strangers.
    if (expectLearned != null) {
        val learned = data.learnedSenders.keys()
        if (learned != expectLearned) problems += "learned senders $learned, want $expectLearned"
    }
    val reviewed = data.reviewQueue.open().mapTo(HashSet()) { it.rawSmsId }
    val unread = kept.count { it.effect == Effect.KeptUnread && it !in dropped }
    if (reviewed.size != unread) problems += "${reviewed.size} messages wait for review, want $unread"
    if (uploads.isNotEmpty()) problems += "${uploads.size} messages were sent to the backend"
    return problems
}

/** Net spend of [kept] this month in [WORLD_TODAY]'s month, as Home's hero states it, with the stored [cards] and the senders in [listed] on the list of cards. */
fun spentThisMonth(kept: List<GenMessage>, cards: List<Instrument>, listed: Set<String> = emptySet()): Paise {
    val month = WORLD_TODAY.withDayOfMonth(1)
    val counted = counted(kept, cards, listed).filter { m -> m.at.indiaDate().let { !it.isBefore(month) && !it.isAfter(WORLD_TODAY) } }
    val gross = counted.sumOf { (it.effect as? Effect.Spend)?.amount?.value ?: 0L }
    val refunds = counted.sumOf { (it.effect as? Effect.Refund)?.amount?.value ?: 0L }
    return Paise((gross - refunds).coerceAtLeast(0))
}

/** Every text a screen state holds, with where it is, ids left out. NBSP reads as a space. */
fun texts(root: Any?, path: String = "state"): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    val seen = java.util.IdentityHashMap<Any, Boolean>()
    fun walk(v: Any?, at: String) {
        when (v) {
            null -> return
            is String -> out += at to v.replace('\u00A0', ' ')
            is Iterable<*> -> v.forEachIndexed { i, e -> walk(e, "$at[$i]") }
            is Map<*, *> -> v.values.forEachIndexed { i, e -> walk(e, "$at{$i}") }
            is Pair<*, *> -> { walk(v.first, "$at.first"); walk(v.second, "$at.second") }
            else -> {
                val type = v.javaClass
                // Only the screens' own state classes: the model's objects hold issuer keys by design.
                if (!type.name.startsWith("dev.thecodepapaya.cardmaxxing.ui.") || type.isEnum) return
                if (seen.put(v, true) != null) return
                var c: Class<*>? = type
                while (c != null && c != Any::class.java) {
                    for (f in c.declaredFields) {
                        if (Modifier.isStatic(f.modifiers) || f.isSynthetic) continue
                        val name = f.name.lowercase()
                        // Ids and list keys are not shown.
                        if (name == "id" || name == "key" || name.endsWith("id") || name.endsWith("ids") || name == "offered") continue
                        f.isAccessible = true
                        walk(f.get(v), "$at.${f.name}")
                    }
                    c = c.superclass
                }
            }
        }
    }
    walk(root, path)
    return out
}

private val UNKNOWN = Regex("\\bunknown\\b", RegexOption.IGNORE_CASE)
private val NULL_WORD = Regex("\\bnull\\b")

/**
 * What no screen may show, whatever the bank: "Unknown", a stored issuer key (`sender:…`, `user:…`), the word "null",
 * or a sender key: a code, never shown.
 */
fun namingProblems(screens: Screens, senderKeys: Set<String>): List<String> {
    val problems = mutableListOf<String>()
    val all = texts(screens.home, "home") + texts(screens.cards, "cards") + texts(screens.benefits, "benefits") +
        screens.details.values.flatMap { texts(it, "detail(${it.last4})") }
    for ((at, text) in all) {
        // A statement day nobody knows yet is a value, not a name: Card detail says so in those two fields only.
        val dayValue = at.endsWith(".statementDay") || at.endsWith(".statementDayShort")
        if (UNKNOWN.containsMatchIn(text) && !dayValue) problems += "$at says \"$text\""
        if ("sender:" in text || "user:" in text) problems += "$at shows a stored key: \"$text\""
        if (NULL_WORD.containsMatchIn(text)) problems += "$at says \"$text\""
        for (key in senderKeys) {
            if (Regex("(?<![A-Za-z0-9])${Regex.escape(key)}(?![A-Za-z0-9])").containsMatchIn(text)) {
                problems += "$at shows the sender key $key as a name: \"$text\""
            }
        }
    }
    for (i in screens.instruments) {
        val n = screens.names
        val forms = listOf("full" to n.full(i), "short" to n.short(i), "tight" to n.tightName(i), "with ending" to n.withEnding(i), "of" to n.of(i.id))
        for ((form, name) in forms) {
            if (name.isBlank() || ':' in name || UNKNOWN.containsMatchIn(name)) problems += "the $form name of ${i.id.value} is \"$name\""
        }
    }
    return problems
}

/**
 * What the screens must say about the cards [kept] left, and must not: the month's spending on Home, every card on
 * Cards and with a page of its own, the bill each bank stated, no benefit on a card nobody matched to the list, and
 * a count of cards still to answer for that is the same on every screen.
 */
fun screenProblems(screens: Screens, world: GenWorld, kept: List<GenMessage>): List<String> {
    val problems = mutableListOf<String>()
    val active = screens.instruments.filterNot { it.archived }
    val listed = screens.catalog?.senders.orEmpty().mapTo(HashSet()) { it.key }
    val wantSpent = Format.money(spentThisMonth(kept, screens.instruments, listed))
    if (screens.home.spent?.amount != wantSpent) problems += "Home says ${screens.home.spent?.amount} spent this month, the messages add up to $wantSpent"
    if (screens.home.loading || screens.home.error != null) problems += "Home did not load: ${screens.home.error}"
    if (screens.cards.loading || screens.cards.error) problems += "Cards did not load"
    if (screens.benefits.loading || screens.benefits.error) problems += "Benefits did not load"
    if (screens.home.hasInstruments != active.isNotEmpty()) problems += "Home hasInstruments=${screens.home.hasInstruments} with ${active.size} cards"
    if (screens.home.catalogReady != (screens.catalog != null) || screens.benefits.catalogReady != (screens.catalog != null)) problems += "catalogReady is wrong"

    // The one count behind every "Which card is this?".
    val unanswered = active.count { screens.names.needsAnswer(it) }
    if (screens.home.unmappedCards != unanswered) problems += "Home counts ${screens.home.unmappedCards} cards to answer for, there are $unanswered"
    if (screens.benefits.unmappedCards != unanswered) problems += "Benefits counts ${screens.benefits.unmappedCards} cards to answer for, there are $unanswered"
    val asking = screens.cards.newlyDetected.map { it.id }.toSet()
    val shouldAsk = active.filter { screens.names.needsAnswer(it) }.map { it.id }.toSet()
    if (asking != shouldAsk) problems += "Cards asks about ${asking.size} cards, $unanswered need an answer"

    // Every card and account has its row and its page.
    for (i in screens.instruments) {
        val row = screens.cards.find(i.id.value)
        if (row == null) problems += "no row on Cards for ${i.id.value}"
        val page = screens.details[i.id]
        if (page == null || page.notFound || page.error || page.loading) problems += "no page for ${i.id.value}"
        if (page != null && page.title.isBlank()) problems += "the page of ${i.id.value} has no title"
        if (page != null && page.recent.isEmpty() && screens.events.any { it.instrumentId == i.id && (it is Spend || it is Refund) }) problems += "the page of ${i.id.value} lists no payments"
        // Honest benefits: a card with no card of the list chosen has none.
        val hasProduct = screens.names.product(i) != null
        if (!hasProduct && page?.benefits?.isNotEmpty() == true) problems += "benefits on the page of a card nobody matched: ${i.id.value}"
    }
    val matched = screens.instruments.filter { screens.names.product(it) != null }.mapTo(HashSet()) { it.id }
    (screens.benefits.loungeEntitlements + screens.benefits.otherBenefits).filter { it.instrumentId !in matched }
        .forEach { problems += "Benefits lists ${it.benefit.title} on a card nobody matched: ${it.instrumentId.value}" }
    screens.home.benefitTotals.flatMap { it.byCard }.filter { it.instrumentId !in matched }.forEach { problems += "Home counts a benefit on a card nobody matched: ${it.instrumentId.value}" }

    // Bills: the due date a bank stated is the one Home shows for that card.
    val stated: Map<GenCard, LocalDate> = counted(kept, screens.instruments, listed).mapNotNull { m ->
        when (val e = m.effect) {
            is Effect.Statement -> e.dueDate?.let { m.card!! to it }
            is Effect.Due -> m.card!! to e.dueDate
            else -> null
        }
    }.toMap()
    for ((card, due) in stated) {
        val i = screens.instruments.withDigitsOf(card).singleOrNull() ?: continue
        if (i.archived || i.kind != InstrumentKind.CREDIT_CARD) continue
        val row = screens.home.dues.firstOrNull { it.instrumentId == i.id }
        if (row == null) problems += "Home has no bill for $card, due $due" else if (row.dueDate != due || row.predicted) problems += "Home's bill for $card is ${row.dueDate} (predicted=${row.predicted}), the bank said $due"
        val page = screens.details[i.id]
        if (page?.cycle == null && page?.cycleMissingHint == null) problems += "the page of $card says nothing about its bill"
    }
    return problems + namingProblems(screens, world.keys)
}

fun <T> List<T>.report(limit: Int = 25): String = "$size problems:\n" + take(limit).joinToString("\n") { "  - $it" } + if (size > limit) "\n  … and ${size - limit} more" else ""

/** Only for a failure message: the events of [card] as short words. */
fun List<Event>.brief(): String = joinToString { it::class.simpleName.orEmpty() }

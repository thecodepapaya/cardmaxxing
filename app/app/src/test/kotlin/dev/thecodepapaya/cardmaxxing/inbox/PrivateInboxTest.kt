package dev.thecodepapaya.cardmaxxing.inbox

import android.app.Application
import dev.thecodepapaya.cardmaxxing.anycard.AnyCardPhone
import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.OwnReports
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.pack.WalletDirectory
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StructuralAdmissionGate
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import dev.thecodepapaya.cardmaxxing.sms.InboxMessage
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import javax.xml.parsers.SAXParserFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * Runs a real inbox through the app's own graph (the import, the database, the screens' source) on the pack in the app, and
 * writes what became of every message. Skipped unless `CC_PRIVATE_INBOX` names a backup file; how to run it is in
 * app/README.md, "Your own inbox". There is no network and no phone model.
 *
 * What it reads and writes is personal data: the report goes to the directory `CC_PRIVATE_INBOX_OUT` and nowhere else, and
 * test output, which Gradle keeps, gets counts only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PrivateInboxTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val engine = DefaultTemplateEngine()
    private val gate = StructuralAdmissionGate(TestPacks.wording)

    @Test
    fun `a private inbox gives a report`() = runBlocking {
        val file = System.getenv("CC_PRIVATE_INBOX")?.takeIf { it.isNotBlank() }
        assumeTrue("CC_PRIVATE_INBOX is not set", file != null)
        val out = File(requireNotNull(System.getenv("CC_PRIVATE_INBOX_OUT")) { "CC_PRIVATE_INBOX_OUT: a directory outside the repo for the report" }).canonicalFile
        require(generateSequence(out) { it.parentFile }.none { File(it, ".git").exists() }) { "CC_PRIVATE_INBOX_OUT is inside a git checkout" }
        out.mkdirs()

        val inbox = BackupFile.received(File(file!!)).sortedBy { it.receivedAt }.mapIndexed { i, m -> InboxMessage(i + 1L, m) }
        require(inbox.isNotEmpty()) { "no received message in the file" }
        // Messages from this India day on arrive one by one through the receiver's path, the ones before by the import.
        val liveFrom = System.getenv("CC_PRIVATE_INBOX_LIVE_FROM")?.let { LocalDate.parse(it).atStartOfDay(INDIA).toInstant() } ?: Instant.MAX
        val (old, live) = inbox.partition { it.sms.receivedAt < liveFrom }

        AnyCardPhone(app, pack = Pack.bundled(), clock = Clock.fixed(inbox.last().sms.receivedAt, ZoneOffset.UTC)).use { phone ->
            PackStore(phone.data, CurrentPack(phone.current.pack), CatalogKeys.of(emptyMap(), allowTestKey = false), phone.clock).load()
            phone.importRows(old, batchSize = 200)
            live.forEach { phone.sms.onArrival(listOf(it.sms)) }
            Report(phone, inbox).write(out)
            assertEquals("nothing was offered to the server", 0, phone.uploads.size)
        }
    }

    private inner class Report(private val phone: AnyCardPhone, private val inbox: List<InboxMessage>) {
        private val text = StringBuilder()
        private fun line(s: String = "") = text.append(s).append('\n')

        suspend fun write(out: File) {
            val raws = phone.data.rawSms.getAll().associateBy { it.id }
            val review = phone.data.reviewQueue.open().associateBy { it.rawSmsId }
            val all = phone.data.events.getAll()
            val instruments = phone.data.instruments.getAll()
            val listed = phone.data.syncState.listedSenders()
            val origin: (EventId) -> EventOrigin? = { id -> raws[RawSmsId(id.value.split(':')[1])]?.let { EventOrigin(it.senderKey, it.senderKey in listed, it.receivedAt) } }
            val counted = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(all, instruments, originOf = origin)
            val shown = phone.ui.events.first()
            assertEquals("the screens count the same events", counted.kept.map { it.id }.toSet(), shown.map { it.id }.toSet())
            val eventOf = all.groupBy { (it.source as EventSource.Sms).rawSmsId }

            val rows = inbox.map { row(phone.sms.senders.filter, it, raws, review, eventOf) }
            File(out, "messages.jsonl").writeText(rows.joinToString("") { it.json() + "\n" })
            val transfers = counted.kept.filterIsInstance<OwnTransfer>().associateBy { it.id }
            File(out, "events.jsonl").writeText(all.joinToString("") { event(it, counted.kept.mapTo(HashSet()) { k -> k.id }, counted.duplicateOf[it.id], transfers[it.id]) + "\n" })

            line("${inbox.size} received messages, ${inbox.first().sms.receivedAt} to ${inbox.last().sms.receivedAt}")
            line()
            line("OUTCOMES"); rows.groupingBy { it.outcome }.eachCount().toSortedMap().forEach { (k, n) -> line("  $n  $k") }
            line()
            line("OUTCOMES BY HEADER SUFFIX (gate: passes the body test of an unknown sender)")
            for ((suffix, of) in rows.groupBy { it.suffix }.toSortedMap()) line("  $suffix: ${of.size} messages, ${of.count { it.gate }} pass the gate, ${of.count { it.outcome == "parsed" }} parsed")
            line()
            line("BY MONTH (messages / pass the gate / parsed / in review / counted spends / net spend)")
            for ((month, of) in rows.groupBy { YearMonth.from(it.at.atZone(INDIA)) }.toSortedMap()) {
                val money = counted.kept.filter { YearMonth.from(it.occurredAt.atZone(INDIA)) == month }
                val net = money.sumOf { (it as? Spend)?.amount?.value ?: -((it as? Refund)?.amount?.value ?: 0L) }
                line("  $month  ${of.size} / ${of.count { it.gate }} / ${of.count { it.outcome == "parsed" }} / ${of.count { it.outcome.startsWith("review") }} / ${money.count { it is Spend }} / ${rupees(net)}")
            }
            line()
            line("OWN TRANSFERS (debits that are no spend)")
            transfers.values.groupingBy { "${it.instrumentId.value} to ${it.to.value}" }.eachCount().toSortedMap().forEach { (k, n) -> line("  $n  $k") }
            line()
            text.wallets(phone.current.pack.wallets, rows, instruments, counted.kept)
            line("SENDERS (messages: outcomes)")
            for ((key, of) in rows.groupBy { it.key to it.standing }.entries.sortedByDescending { it.value.size }) {
                if (key.second == "personal") continue
                line("  ${key.first} ${key.second} ${of.size}: " + of.groupingBy { it.outcome }.eachCount().toSortedMap())
            }
            line()
            line("INSTRUMENTS")
            val balances = DefaultBalanceTracker().estimateAll(instruments, counted.kept + counted.readingsFromRemoved)
            val reporters = OwnReports.reporters(all, instruments, origin)
            for (i in instruments.sortedBy { it.id.value }) {
                line("  ${i.id.value}  ${i.kind}  ${i.issuerId}  ${i.last4}${i.accountKind?.let { "  $it" }.orEmpty()}${i.away?.let { "  $it" }.orEmpty()}")
                line("    events: " + all.filter { it.instrumentId == i.id }.groupingBy { it::class.simpleName }.eachCount() + ", counted ${counted.kept.count { it.instrumentId == i.id }}")
                line("    senders: " + reporters[i.id].orEmpty().joinToString { "${it.senderKey}${if (it.counts) "" else " (not counted)"} ${it.messages}" })
                for (b in balances.filter { it.anchor.instrumentId == i.id }) line("    ${b.anchor.kind}: ${rupees(b.amount.value)} ${b.basis}, said ${rupees(b.anchor.amount.value)} at ${b.anchor.observedAt}, ${b.eventsApplied} events since")
                counted.kept.filter { it.instrumentId == i.id && it is Spend }.groupBy { YearMonth.from(it.occurredAt.atZone(INDIA)) }.toSortedMap()
                    .forEach { (m, s) -> line("    $m: ${s.size} spends, ${rupees(s.sumOf { (it as Spend).amount.value })}") }
            }
            File(out, "report.txt").writeText(text.toString())
            println("private inbox: ${inbox.size} messages, ${all.size} events, ${instruments.size} instruments, ${instruments.count { it.accountKind != null }} accounts with a kind, ${instruments.count { it.isAbroad && it.isAccount }} accounts and ${instruments.count { it.isAbroad && it.isCard }} cards of other countries, ${review.values.count { it.account != null }} of ${review.size} messages in review ask about ${review.values.mapNotNull { it.account }.distinct().size} accounts; report in $out")
        }
    }

    /** Each wallet of the pack: what became of the messages that name it, the credits by whose money they are, and its balance beside the last one printed. */
    private fun StringBuilder.wallets(directory: WalletDirectory, rows: List<Row>, instruments: List<Instrument>, kept: List<Event>) {
        fun line(s: String) = append(s).append('\n')
        line("WALLETS (named: the message names this wallet; other: the rest of what its headers sent)")
        val balances = DefaultBalanceTracker().estimateAll(instruments.filter { it.isWallet }, kept, rows.last().at.atZone(INDIA).toLocalDate())
        for (p in directory.headers.flatMap(directory::providersFor).distinct().sortedBy { it.id }) {
            val sent = rows.filter { it.key in p.headers }
            if (sent.isEmpty()) continue
            val (named, other) = sent.partition { directory.match(it.key, it.body)?.id == p.id }
            line("  ${p.id}: ${named.size} named: ${named.groupingBy { it.outcome }.eachCount().toSortedMap()}; ${other.size} other: ${other.groupingBy { it.outcome }.eachCount().toSortedMap()}")
            val wallet = instruments.firstOrNull { it.isWallet && it.issuerId == p.id } ?: continue
            val events = kept.filter { it.instrumentId == wallet.id }
            val credits = events.filterIsInstance<PaymentReceived>()
            line("    " + events.groupingBy { it::class.simpleName }.eachCount() + "; credits: ${credits.count { it.promotional }} given by the provider, ${credits.count { !it.promotional }} the user's, ${credits.count { it.expiresOn != null }} with a last day")
            line("    loads told by a card or account: ${kept.count { it is OwnTransfer && it.to == wallet.id || it is Spend && it.loadedTo == wallet.id }}")
            for (b in balances.filter { it.anchor.instrumentId == wallet.id }) line("    balance ${rupees(b.amount.value)}, printed ${rupees(b.anchor.amount.value)} at ${b.anchor.observedAt}, ${b.eventsApplied} events since")
        }
        line("")
    }

    /** What became of one message. [standing] is how the phone knows the sender, [gate] whether the text alone would admit it. */
    private class Row(
        val at: Instant, val header: String, val key: String, val suffix: String, val standing: String, val outcome: String, val gate: Boolean,
        val learnedGate: Boolean, val raw: RawSms?, val detected: String?, val events: List<Event>, val body: String, val id: String,
    ) {
        fun json(): String = buildJsonObject {
            put("id", id); put("at", at.atZone(INDIA).toLocalDateTime().toString()); put("header", header); put("key", key); put("suffix", suffix)
            put("standing", standing); put("outcome", outcome); put("gate", gate); put("learned_gate", learnedGate)
            put("by", raw?.parsedBy?.name); put("template", raw?.templateId); put("detected", detected); put("event", events.firstOrNull()?.id?.value); put("body", body)
        }.toString()
    }

    private fun row(filter: SenderFilter, m: InboxMessage, raws: Map<RawSmsId, RawSms>, review: Map<RawSmsId, ReviewItem>, eventOf: Map<RawSmsId, List<Event>>): Row {
        val sms = m.sms
                val parsed = filter.parse(sms.senderHeader)
        val verdict = filter.classify(sms.senderHeader)
        val standing = when (verdict) {
            is SenderVerdict.Known -> verdict.standing.name
            is SenderVerdict.Unknown -> "UNKNOWN"
            is SenderVerdict.Rejected -> when {
                // "AX-600001-P": an advertiser's registered header has digits only, but it is no person's number.
                parsed == null || sms.senderHeader.none { it.isLetter() } -> "personal"
                else -> verdict.reason.name
            }
        }
        val id = RawSmsIds.of(parsed?.key.orEmpty(), sms.receivedAt, sms.body)
        val raw = raws[id]
        val outcome = when {
            raw == null -> if (verdict is SenderVerdict.Rejected) "refused by header" else "not kept"
            raw.status == ParseStatus.PENDING -> "held"
            raw.status == ParseStatus.IN_REVIEW -> "review: ${review[id]?.reason}"
            raw.status == ParseStatus.PARSED && eventOf[id].isNullOrEmpty() -> "parsed, no event"
            else -> raw.status.name.lowercase()
        }
        val canonical = engine.canonicalText(sms.body)
        val business = standing != "personal"
        return Row(
            sms.receivedAt, sms.senderHeader, parsed?.key.orEmpty(), if (!business) "personal" else parsed?.category?.toString() ?: "none", standing, outcome,
            business && gate.admits(canonical), business && gate.admitsFromLearned(canonical), raw, review[id]?.detectedType?.name, eventOf[id].orEmpty(),
            if (business) sms.body else "", id.value,
        )
    }

    private fun event(e: Event, counted: Set<EventId>, duplicateOf: EventId?, transfer: OwnTransfer?): String = buildJsonObject {
        fun JsonObjectBuilder.merchant(raw: String?, category: String?, ref: String?) { put("merchant", raw); put("category", category); put("upi_ref", ref) }
        put("id", e.id.value); put("raw", (e.source as? EventSource.Sms)?.rawSmsId?.value); put("type", e::class.simpleName); put("instrument", e.instrumentId.value)
        put("at", e.occurredAt.atZone(INDIA).toLocalDateTime().toString()); put("counted", e.id in counted); put("duplicate_of", duplicateOf?.value); put("own_transfer_to", transfer?.to?.value)
        (e as? MoneyEvent)?.let { put("paise", it.amount.value); put("foreign", it.foreign?.toString()) }
        (e as? PaymentReceived)?.let { put("promotional", it.promotional); put("expires_on", it.expiresOn?.toString()) }
        (e as? Spend)?.let { put("rail", it.rail.name); merchant(it.merchantRaw, it.category, it.upiRef) }
        (e as? Refund)?.let { put("rail", it.rail.name); merchant(it.merchantRaw, it.category, it.upiRef) }
        when (e) { is Spend -> e.balanceAfter; is Refund -> e.balanceAfter; is PaymentReceived -> e.balanceAfter; is BalanceUpdate -> e.reading; else -> null }?.let { put("reading", it.kind.name); put("reading_paise", it.amount.value) }
    }.toString()

    private fun rupees(paise: Long) = "Rs %,d.%02d".format(paise / 100, Math.abs(paise % 100))

    private companion object {
        val INDIA: ZoneId = ZoneId.of("Asia/Kolkata")
    }
}

/** An "SMS Backup & Restore" file (`<sms address date date_sent type body/>`), read as a stream: its pictures are large. */
private object BackupFile {
    /** Received text messages, with the time the app would take ([dev.thecodepapaya.cardmaxxing.sms.ContentResolverInboxReader]). */
    fun received(file: File): List<IncomingSms> {
        val out = ArrayList<IncomingSms>()
        SAXParserFactory.newInstance().newSAXParser().parse(file, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                if (qName != "sms" || a.getValue("type") != "1") return
                val sent = a.getValue("date_sent")?.toLongOrNull() ?: 0L
                val at = if (sent > 0) sent else a.getValue("date").toLong()
                val address = a.getValue("address").orEmpty()
                val body = a.getValue("body").orEmpty()
                if (address.isNotBlank() && body.isNotEmpty()) out += IncomingSms(address, body, Instant.ofEpochMilli(at))
            }
        })
        return out
    }
}

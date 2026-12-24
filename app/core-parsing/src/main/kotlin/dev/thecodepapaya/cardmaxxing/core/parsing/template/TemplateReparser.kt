package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode

/** The template result of re-running one stored message. */
data class ReparseResult(val rawSmsId: RawSmsId, val report: TrialReport)

/**
 * Re-parsing of stored messages when new templates arrive (D54, template-format.md section 11).
 * Runs [DefaultTemplateEngine] in mode REPARSE, so retired templates are tried too; withdrawn ones never are.
 * Template state in [store] is updated after every match. The backend is never called from here.
 */
class TemplateReparser(
    private val engine: DefaultTemplateEngine,
    private val store: TemplateStore,
) {
    /**
     * Which stored messages need re-running after a sync: those PENDING or IN_REVIEW, those parsed by a template
     * that is now withdrawn, and those the structural extractor parsed from a sender one of the added or changed
     * templates names ([changedSenders], normalised keys): a template, where one matches, replaces the structural
     * parse (phone-data-model.md 8.1). DISMISSED messages are never re-parsed automatically.
     */
    fun selectForReparse(
        messages: List<RawSms>,
        withdrawnIds: Set<String> = currentlyWithdrawn(),
        changedSenders: Set<String> = emptySet(),
    ): List<RawSms> =
        messages.filter { m ->
            when (m.status) {
                ParseStatus.PENDING, ParseStatus.IN_REVIEW -> true
                ParseStatus.PARSED -> when (m.parsedBy) {
                    ParsedBy.TEMPLATE, ParsedBy.BACKEND_TEMPLATE -> m.templateId in withdrawnIds
                    ParsedBy.STRUCTURAL -> m.senderKey in changedSenders
                    else -> false
                }
                ParseStatus.DISMISSED -> false
            }
        }

    /** Sender keys named by the templates [applied] inserted or changed. */
    fun changedSenders(applied: TemplateApplyResult): Set<String> =
        store.all.filter { it.template.id in applied.changedIds }.flatMapTo(HashSet()) { it.template.senders }

    /** Ids of templates now withdrawn in the store. */
    fun currentlyWithdrawn(): Set<String> =
        store.all.filter { it.template.status == dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus.WITHDRAWN }
            .map { it.template.id }.toSet()

    /** Re-runs [messages] in mode REPARSE, oldest first, recording each match in the store. */
    fun reparse(messages: List<RawSms>): List<ReparseResult> =
        messages.sortedWith(compareBy<RawSms> { it.receivedAt }.thenBy { it.id.value }).map { sms ->
            val report = engine.evaluate(sms.senderHeader, sms.body, sms.receivedAt, TemplateMode.REPARSE, store.all)
            store.apply(report)
            ReparseResult(sms.id, report)
        }

    /**
     * After a sync: nothing when it changed no template; otherwise re-runs the selected messages.
     * Withdrawals from this sync and earlier ones both count.
     */
    fun afterSync(applied: TemplateApplyResult, messages: List<RawSms>): List<ReparseResult> {
        if (!applied.anyChange) return emptyList()
        return reparse(selectForReparse(messages, currentlyWithdrawn() + applied.newlyWithdrawnIds, changedSenders(applied)))
    }
}

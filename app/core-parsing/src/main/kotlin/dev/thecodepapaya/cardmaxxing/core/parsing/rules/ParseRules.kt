package dev.thecodepapaya.cardmaxxing.core.parsing.rules

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import kotlinx.serialization.Serializable

/**
 * The word lists of the pack's `parse_rules` part; what each decides is in data-pack.md section 17. The words are data, what
 * is done with them is code: no list holds a pattern.
 *
 * [core] is what a list has whatever the pack says: every word the app shipped with, for each list where a missing word could
 * book money wrongly or admit a message. An edit of the file adds to them and takes nothing away. The words that no edit may even
 * add to (marks of rupees, card and account words, where a payment's sentence ends) are in [FixedWords].
 */
enum class WordList(val id: String, val kind: Kind = Kind.PHRASES, core: String = "") {
    // Money and the payment
    MONEY_OUT("money_out", core = "spent, debited, paid, sent, withdrawn, purchase, txn of, transaction of, charged"),
    MONEY_IN("money_in", core = "credited, received, deposited"),
    MONEY_BACK("money_back", core = "refunded, reversed, credited back"),
    BACK_NOUNS("back_nouns", core = "refund, reversal"),
    TXN_NOUNS("txn_nouns", core = "txn, transaction"),
    CARD_USED("card_used"),
    WITHDRAWAL_NOUNS("withdrawal_nouns"),
    SUCCEEDED("succeeded"),
    TRANSFER_RAILS("transfer_rails", core = "neft, imps, rtgs"),
    ATM_WORDS("atm_words", core = "atm, cash withdrawal"),

    // Amounts with no currency mark
    UNMARKED_MOVED("unmarked_moved"),
    UNMARKED_TOLD("unmarked_told"),
    UNMARKED_SUBJECTS("unmarked_subjects", Kind.GRAMMAR),
    UNMARKED_OUT("unmarked_out"),
    UNMARKED_IN("unmarked_in"),
    BEFORE_A_BALANCE("before_a_balance", Kind.SINGLE),
    COUNTED_THINGS(
        "counted_things",
        core = "point, points, miles, coin, coins, unit, units, share, shares, securities, nav, gb, mb, data, sms, minutes, " +
            "voucher, vouchers, coupon, coupons, bond, bonds",
    ),
    CODES_AND_REQUESTS("codes_and_requests", core = "otp, code, pin, password, passcode, cvv, request, requests"),

    // Payments that were not made, or not yet
    FAILED(
        "failed",
        core = "declined, failed, unsuccessful, not successful, not processed, could not be, couldn't be, couldnt be, " +
            "unable to, was blocked, is blocked, cancelled, canceled, rejected, not completed, insufficient",
    ),
    FUTURE_AUXILIARIES("future_auxiliaries", Kind.GRAMMAR, core = "will, to, shall, can, may, could, would, might, should"),
    FUTURE_VERBS("future_verbs", core = "debited, credited, charged, deducted, processed, refunded, reversed"),
    SCHEDULED("scheduled", core = "is scheduled, scheduled for"),
    INITIATED_WORDS("initiated_words", core = "initiated"),
    MANDATE_WORDS("mandate_words", core = "mandate"),
    MANDATE_STATES("mandate_states", core = "created, registered, set up, setup, approved"),
    REQUEST_WORDS("request_words", core = "request"),
    REQUEST_STATES("request_states", core = "received, raised"),
    NOT_MADE(
        "not_made",
        core = "due, reminder, upcoming, pending, scheduled, awaiting, under process, in process, being processed, initiated, " +
            "on hold, blocked, approval, under review, disputed, attempted, did you, denied, timed out, could not, " +
            "not permitted, not allowed, not approved, not authorised, not authorized, returned, bounced, dishonoured, " +
            "dishonored, unpaid",
    ),
    NOT_COMPLETE("not_complete", Kind.GRAMMAR, core = "to be, can be, not, if, yet, must, should, please, convert, converted, eligible"),
    CONDITIONS(
        "conditions", Kind.GRAMMAR,
        core = "if, in case, once, when, unless, whenever, only after, provided that, in the event of, in the event that, in event of, " +
            "should the, should your, should you, on cancellation, upon cancellation, subject to cancellation, subject to approval, " +
            "subject to confirmation",
    ),
    ASKED_FOR(
        "asked_for", Kind.GRAMMAR,
        core = "approve, authorise, authorize, confirm, complete, attempt, allow, decline, for, to, if, per, every, any, each, " +
            "max, maximum, min, minimum, suspicious",
    ),
    NOT_A_WITHDRAWAL(
        "not_a_withdrawal",
        core = "request, requests, requested, pending, under process, in process, limit, up to, upto, free, charge, charges, " +
            "fee, fees",
    ),

    // One-time codes and offers
    OTP_NAMES(
        "otp_names",
        core = "otp, one-time password, one time password, verification code, security code, passcode, auth code, " +
            "authentication code",
    ),
    OFFER_PHRASES(
        "offer_phrases", Kind.ANYWHERE,
        core = "pre-approved, preapproved, apply now, click here, limited period, offer valid, exclusive offer, get up to, " +
            "loan of up to, upgrade now, avail now, shop now, book now, instant loan",
    ),
    OFFER_WORDS("offer_words", core = "hurry, win, use code"),
    OFFER_INVITES(
        "offer_invites",
        core = "get, win, earn, avail, enjoy, grab, unlock, upgrade, redeem, activate, save, refer, apply, borrow, convert, " +
            "looking for, need, want, claim your, claim now, claim rs, claim inr, claim a, claim an, claim up, you can, " +
            "you could, you may",
    ),
    OFFER_PROMISES(
        "offer_promises",
        core = "get you, gets you, pre-approved, preapproved, pre-qualified, prequalified, you are eligible, you're eligible, " +
            "you are entitled, you're entitled, on spend, on spends, on spending, get up to, get upto",
    ),
    OFFER_SELLS(
        "offer_sells",
        core = "instantly, instant, up to, upto, eligible, offer, offers, within minutes, in minutes, on approval, when you, " +
            "once you, after you, on your next",
    ),
    OFFER_TOPICS(
        "offer_topics",
        core = "emi, emis, convert, point, points, cash back, cashback, reward, rewards, offer, offers, voucher, vouchers, " +
            "save, earn, win, off",
    ),
    OTHER_SUBJECTS(
        "other_subjects",
        core = "fee, fees, charge, charges, penalty, surcharge, markup, emi, emis, instalment, instalments, installment, " +
            "installments, reward point, points, miles, voucher, vouchers, terms, interest, gst",
    ),

    // Cards, accounts, balances and bills
    AVAILABLE_WORDS("available_words", core = "avlbl, avl, avbl, available, avail"),
    BALANCE_WORDS("balance_words", Kind.GRAMMAR, core = "bal, balance"),
    BALANCE_KINDS("balance_kinds", core = "closing, current, ledger, clear, total"),
    LIMIT_WORDS("limit_words", core = "limit, lmt"),
    OUTSTANDING_WORDS("outstanding_words", core = "outstanding"),
    STATEMENT_WORDS("statement_words", core = "statement, stmt, e-statement, estatement, e-stmt, estmt"),
    DUE_CUES(
        "due_cues",
        core = "due on, due by, due before, payable on, payable by, payable before, pay by, pay before, due date, last date",
    ),
    PAYS_A_BILL(
        "pays_a_bill", Kind.GRAMMAR,
        core = "payment, paid, bill, dues, towards, transfer, transferred, deposit, cash, cheque, upi, neft, imps, rtgs, bbps, " +
            "nach, ecs, autopay, auto-pay, autodebit, auto-debit, net banking, netbanking, mobile banking, atm, branch, a/c, " +
            "acc, acct, account, saving, savings, self",
    ),
    ANOTHER_SUM(
        "another_sum", Kind.GRAMMAR,
        core = "fee, fees, charge, charges, markup, gst, tax, bal, balance, limit, lmt, cash back, cashback, refund, refunded, " +
            "discount, due, outstanding, rate, emi, avl, avbl, avail, available, left, remaining, spend, can, offer",
    ),
    INTERNATIONAL_WORDS("international_words"),
    SERVICE_WORDS("service_words", Kind.GRAMMAR),

    // Whose money, and who was paid
    PAYEE_CUES("payee_cues", Kind.SINGLE),
    PAYER_CUES("payer_cues", Kind.SINGLE),
    OTHER_PARTY_WORDS("other_party_words", core = "beneficiary, payee, recipient, receiver, remitter, sender, payer"),
    OWN_TRANSFER_NOUNS("own_transfer_nouns", core = "transfer, transaction, txn, remittance, neft, imps, rtgs"),
    HOLDING_WORDS(
        "holding_words", Kind.SINGLE,
        core = "wallet, fastag, loan, policy, folio, demat, trading, epf, pf, ppf, nps, uan, loyalty, membership, broadband, " +
            "postpaid, prepaid, gift, metro, sim, health, forex, meal, merchant, paylater",
    ),
    HOLDING_ACCOUNT_WORDS("holding_account_words", Kind.SINGLE, core = "reward, rewards, points"),
    HOLDING_MENTIONS(
        "holding_mentions",
        core = "wallet, fastag, folio, policy, premium, epf, pf, ppf, nps, uan, sip, nav, units, recharge, demat, gift card, " +
            "prepaid, pay later, paylater",
    ),
    FUND_WORDS("fund_words", core = "folio, nav, units, uan"),
    NUMBERED_THINGS(
        "numbered_things", Kind.SINGLE,
        core = "sip, reward, rewards, subscription, order, booking, ticket, invoice, mobile, connection",
    ),
    PEOPLE_WORDS("people_words", Kind.SINGLE, core = "member, customer, consumer, subscriber, user"),
    PPF_ACCOUNTS("ppf_accounts"),
    SSY_ACCOUNTS("ssy_accounts"),
    RD_ACCOUNTS("rd_accounts"),
    FD_ACCOUNTS("fd_accounts"),
    PARTY_STOPS("party_stops", Kind.GRAMMAR),
    PARTY_STOP_STARTS("party_stop_starts", Kind.GRAMMAR),
    NOT_A_PARTY("not_a_party", Kind.GRAMMAR),
    REFERENCE_LABELS("reference_labels"),

    // Names that hold a deciding word
    NAME_ENDS(
        "name_ends", Kind.SINGLE,
        core = "on, ref, refno, upi, avl, avbl, avail, available, bal, not, via, using, through, thru, vide, rrn, utr, txn, " +
            "has, have, is, was, will, from, by, to, at, for, towards, if, with, in, you, we, call, sms, neft, imps, rtgs",
    ),
    NAMING_WORDS(
        "naming_words", Kind.SINGLE,
        core = "point, points, miles, fee, fees, charge, charges, penalty, surcharge, markup, emi, emis, instalment, " +
            "instalments, installment, installments, voucher, vouchers, terms, interest, gst, cashback, reward, rewards, " +
            "offer, offers, save, earn, win, off, convert, apply, now, hurry, statement, stmt, due, dues, refund, refunds, " +
            "reversal, limit, lmt, balance, outstanding, minimum, min, total, eligible, instant, instantly, get, avail, " +
            "loan, deal, deals",
    ),
    OUTCOME_WORDS(
        "outcome_words", Kind.SINGLE,
        core = "declined, failed, unsuccessful, cancelled, canceled, rejected, insufficient, blocked, scheduled, mandate, " +
            "request, initiated, registered, approved, created, spent, debited, paid, sent, withdrawn, purchase, credited, " +
            "received, deposited, refunded, reversed, charged, used, successful, completed",
    ),
    PLAIN_WORDS(
        "plain_words", Kind.SINGLE,
        core = "annual, late, joining, renewal, processing, monthly, quarterly, yearly, payment, payments, service, finance, " +
            "cash, bank, credit, debit, home, personal, car, conversion, transaction, bill, transfer, the, and, of, or, " +
            "your, due, to, as, an",
    ),

    // Which kind of message
    VOUCHER_SIGNS("voucher_signs", Kind.ANYWHERE),
    TERMS_SIGNS("terms_signs", Kind.ANYWHERE),
    STATEMENT_SIGNS("statement_signs", Kind.ANYWHERE),
    EMI_SIGNS("emi_signs", Kind.ANYWHERE),
    POINTS_SIGNS("points_signs", Kind.ANYWHERE),
    FEE_WORDS("fee_words"),
    FEE_SIGNS("fee_signs", Kind.ANYWHERE),
    DUE_SIGNS("due_signs", Kind.ANYWHERE),
    BALANCE_SIGNS("balance_signs"),

    // Wallets
    WALLET_OUT("wallet_out", core = "paid, debited, spent, deducted"),
    WALLET_IN("wallet_in", core = "added, credited, loaded, received, deposited"),
    WALLET_ADDED("wallet_added", core = "added, loaded"),
    WALLET_BACK("wallet_back", core = "refunded, reversed, credited back, added back"),
    WALLET_PAYMENT_NOUNS("wallet_payment_nouns", core = "payment, transaction, txn, purchase"),
    WALLET_SUCCEEDED("wallet_succeeded"),
    WALLET_FAILED(
        "wallet_failed",
        core = "declined, failed, unsuccessful, not successful, cancelled, canceled, rejected, insufficient, unable, could not, " +
            "not completed, not processed, blocked",
    ),
    WALLET_PENDING(
        "wallet_pending",
        core = "pending, processing, under process, in process, scheduled, initiated, requested, attempt, attempted, " +
            "attempting, awaiting, on hold, shortly, soon, tomorrow",
    ),
    WALLET_CONDITIONS("wallet_conditions", Kind.GRAMMAR, core = "if, when, once, unless, whenever, every, each, waiting for you"),
    WALLET_NOT_MONEY("wallet_not_money", core = "off, limit, loan, coupon, coupons, discount"),
    WALLET_SAVINGS("wallet_savings", core = "back, cash back, cashback, reward, rewards, bonus, saving, savings"),
    WALLET_OTHER_PRODUCTS(
        "wallet_other_products", Kind.GRAMMAR,
        core = "later, debit, gift, e-gift, egift, upi, lite, reward, rewards, point, points, coin, coins, card, cards, " +
            "voucher, vouchers, coupon, coupons, offer, offers, loan, emi",
    ),
    WALLET_OTHER_BALANCES(
        "wallet_other_balances", Kind.GRAMMAR,
        core = "previous, opening, old, last, minimum, min, point, points, reward, rewards, cash back, cashback, coin, coins, " +
            "card, cards, a/c, account, bank, loan, credit, savings",
    ),
    WALLET_BALANCE_BOUNDS("wallet_balance_bounds", core = "low, below, less than, minimum, at least, or more, above, maintain, keep, add"),
    WALLET_ORDER_NEWS("wallet_order_news", core = "delivered, dispatched, shipped, out for delivery, on the way, on its way, packed"),
    WALLET_OTHER_MEANS("wallet_other_means", core = "upi, net banking, netbanking, cash, cod"),
    WALLET_GIFT_WORDS("wallet_gift_words"),
    WALLET_OFFER_THINGS("wallet_offer_things"),
    WALLET_NAME_ENDS("wallet_name_ends", Kind.GRAMMAR),
    WALLET_NOT_A_PARTY("wallet_not_a_party", Kind.GRAMMAR),
    WALLET_GENERIC_NAMES("wallet_generic_names", Kind.SINGLE),
    UNLISTED_WALLET_VERBS(
        "unlisted_wallet_verbs",
        core = "paid, debited, spent, deducted, withdrawn, sent, transferred, deposited, credited, received, refunded, " +
            "reversed, added, loaded",
    ),

    // Two messages about one payment
    STEP_RECEIVED("step_received"),
    STEP_TAKEN_IN("step_taken_in"),
    STEP_CREDITED("step_credited"),
    ORDER_CONFIRMED("order_confirmed"),
    ;

    val core: List<String> = if (core.isEmpty()) emptyList() else core.split(", ")

    enum class Kind {
        /** Whole words, one or more. An entry of nothing but everyday words ("to your card") is refused: it would match in every message. */
        PHRASES,

        /** Whole words of the language, or of any bank's message: prepositions, "if", "card". */
        GRAMMAR,

        /** The same, one word each: the engine compares them with one word of the text. */
        SINGLE,

        /** Found anywhere, also inside a longer word ("convert" in "converted"). */
        ANYWHERE,
    }
}

/**
 * Words that are no pack's to change, because one more of them could open the reader: "by" as a mark of rupees would let an
 * unmarked number open an unknown sender, "order" as a card word an order's number, and "was" as a footer would hide "was declined".
 */
internal object FixedWords {
    val RUPEE_MARKS = ParseRules.oneOf(listOf("inr", "rs"))
    val CARD_WORDS = ParseRules.oneOf(listOf("card", "cards", "creditcard", "creditcards", "debitcard", "debitcards", "cc"))
    val ACCOUNT_WORDS = ParseRules.oneOf(listOf("a/c", "ac", "acct", "account", "accounts"))

    /** A payment beside one of these outweighs an advert in the same message. */
    val PAYMENT_MEANS = ParseRules.oneOf(listOf("card", "cards", "cc", "a/c", "ac", "acc", "acct", "account", "vpa", "upi"))

    /** Where the part of a sentence that tells the payment ends ("…, if not done by you call …"). */
    val FOOTERS = ParseRules.oneOf(listOf("if", "in case", "not you", "not u", "not done by", "not by you"))

    /**
     * After "if" or "in case" and the like: what follows is about reaching the bank or about the message itself, and says nothing
     * of whether the money came ("…, if not received contact us", "in case of queries call …").
     */
    val ADVICE = ParseRules.oneOf(
        listOf(
            "call", "contact", "sms", "visit", "report", "write", "email", "e-mail", "dial", "reply", "click", "ignore", "rate us",
            "query", "queries", "question", "questions", "complaint", "complaints", "discrepancy", "assistance", "need help",
            "not you", "not u", "if not received", "if not done", "not done by", "not initiated by", "not requested by", "not made by",
            "not authorised by", "not authorized by", "did not do", "did not make", "did not request", "did not initiate",
            "did not authorise", "did not authorize", "didn't do", "didn't make", "didn't request", "didn't initiate",
            "didn't authorise", "didn't authorize", "reflect", "reflected", "reflecting", "unused", "not used", "expire", "expires",
        ),
    )

    /**
     * After a credit and "if", "once" and the like: what the money can hang on. Any other clause there ("when you next log in", "if not
     * linked") is no condition of it. No pack's to change: one more word here could hide a credit that came.
     */
    val CONTINGENT = ParseRules.oneOf(
        listOf(
            "cancel", "cancelled", "canceled", "cancellation", "return is", "returned", "fails", "failed", "failure", "unsuccessful", "not successful",
            "confirmed", "not confirmed", "confirmation", "delivered", "undelivered", "not delivered", "picked up", "approved", "approval", "accepted",
            "rejected", "declined", "verified", "verification", "completed", "not completed", "not processed", "not available", "unavailable",
            "debited", "deducted", "refunded", "eligible",
        ),
    )

    /** The same, only right after "you": "if you spend Rs 1000". */
    val CONTINGENT_ACTS = ParseRules.oneOf(listOf("spend", "buy", "book", "shop", "pay", "recharge", "refer", "order", "purchase", "return", "transact"))

    /** "Credit card bill": the card is what was paid for. */
    val BILL_NOUNS = ParseRules.oneOf(listOf("bill", "payment", "dues"))

    /**
     * Before a card or account: money came from it, went to it, was paid for it, or the payment is on it. The nearest one counts, so
     * another word among them could turn a payment round ("paid towards your credit card" with "credit" as a source).
     */
    val SOURCE_CUES = setOf("from", "via", "using", "by", "through", "thru", "with")
    val DESTINATION_CUES = setOf("to", "into")
    val BENEFIT_CUES = setOf("towards", "toward", "for", "against")
    val PLACE_CUES = setOf("in", "on", "at")
    val WALLET_INTO_CUES = setOf("to", "into", "in")

    /**
     * What may prove that an account is the user's (phone-data-model.md 8.7, "Founding an account"): money left it, money came and it
     * is what the sentence is about, or its balance is stated. No pack's to change: one more word could make a stranger's account the user's.
     */
    val LEFT_VERBS = ParseRules.oneOf(listOf("debited", "debit", "withdrawn", "deducted", "charged", "spent", "sent", "paid", "transferred"))
    val CAME_VERBS = ParseRules.oneOf(listOf("credited", "credit", "deposited", "received", "refunded", "reversed"))
    val PAYER_NOUNS = ParseRules.oneOf(listOf("sender", "remitter", "payer"))
    val BALANCE_NOUNS = ParseRules.oneOf(listOf("bal", "balance"))

    /** A dot after it does not end the sentence. */
    val ABBREVIATIONS = setOf("rs", "inr", "no", "a/c", "ac", "acc", "acct", "ref", "txn", "avl", "bal")
}

/**
 * The words the fallback reader knows (data-pack.md section 17, P97): the lists of one pack, each with its [WordList.core]. A word
 * the pack adds that says the opposite of its list by a word the app knows is left out ([isBarred]).
 */
class ParseRules private constructor(lists: Map<WordList, List<String>>) {
    private val lists: Map<WordList, Set<String>> =
        lists.mapValues { (list, words) -> (words.filterNot { isBarred(list, it) } + list.core).toSet() }

    operator fun get(list: WordList): Set<String> = lists.getValue(list)

    /**
     * The words of [list] as one group of a regular expression, each literally. The longest first, so the order in the file
     * never matters. An apostrophe stands for both ways of writing it.
     */
    fun any(vararg list: WordList): String = oneOf(list.flatMapTo(LinkedHashSet()) { get(it) })

    @Serializable
    private data class File(val format: Int, val lists: Map<String, List<String>>)

    companion object {
        private const val MAX_WORDS = 100
        private const val MAX_LENGTH = 40
        private const val MIN_ANYWHERE = 4
        private val WORDS = Regex("[a-z0-9]+([ '/-][a-z0-9]+)*")

        /** Words that say nothing about a payment, because any message has them. The schema has the same list. */
        private val COMMON = (
            "a a/c ac account accounts acct amount an and are as at bal balance bank be by card cards cc customer date " +
                "dear for from has have i if in inr is it its money my no not number of on or our rs rupees so that the this " +
                "time to today us was we were will with you your"
            ).split(' ').toSet()

        /** Each names one way the money went, so no words are in two lists of a group, nor in one that says the payment was not made. */
        private val DIRECTIONS = listOf(
            listOf(WordList.MONEY_OUT, WordList.MONEY_IN, WordList.MONEY_BACK, WordList.BACK_NOUNS),
            listOf(WordList.WALLET_OUT, WordList.WALLET_IN, WordList.WALLET_BACK),
        )
        private val NOT_MADE = listOf(
            WordList.FAILED, WordList.SCHEDULED, WordList.INITIATED_WORDS, WordList.NOT_MADE, WordList.WALLET_FAILED, WordList.WALLET_PENDING,
        )

        /** Lists whose words make a text a payment. */
        private val TELLS = DIRECTIONS.flatten() + listOf(
            WordList.TXN_NOUNS, WordList.CARD_USED, WordList.WITHDRAWAL_NOUNS, WordList.SUCCEEDED, WordList.OWN_TRANSFER_NOUNS,
            WordList.UNMARKED_MOVED, WordList.UNMARKED_TOLD, WordList.UNMARKED_OUT, WordList.UNMARKED_IN,
            WordList.WALLET_ADDED, WordList.WALLET_PAYMENT_NOUNS, WordList.WALLET_SUCCEEDED,
        )

        /** Those of [TELLS] that name a payment without saying which way it went. */
        private val NAMES = setOf(WordList.TXN_NOUNS, WordList.CARD_USED, WordList.WITHDRAWAL_NOUNS, WordList.OWN_TRANSFER_NOUNS)

        /** Words beside a payment of either way ("your payment has been credited"), so none says which. */
        private val NO_WAY = listOf("payment", "pay", "credit", "debit", "transfer")

        /** Lists whose words say that there was no payment, or that a figure is something else. */
        private val DENIES = NOT_MADE + listOf(
            WordList.FUTURE_AUXILIARIES, WordList.MANDATE_WORDS, WordList.REQUEST_WORDS, WordList.NOT_COMPLETE, WordList.CONDITIONS,
            WordList.WALLET_CONDITIONS, WordList.OTP_NAMES, WordList.CODES_AND_REQUESTS,
        )
        private val OTHER_FIGURES = listOf(
            WordList.OFFER_PHRASES, WordList.OFFER_WORDS, WordList.OFFER_INVITES, WordList.OFFER_PROMISES, WordList.OFFER_SELLS,
            WordList.OTHER_SUBJECTS, WordList.COUNTED_THINGS, WordList.WALLET_SAVINGS, WordList.AVAILABLE_WORDS, WordList.BALANCE_WORDS,
            WordList.LIMIT_WORDS, WordList.OUTSTANDING_WORDS, WordList.STATEMENT_WORDS,
        )

        /** Lists that take a figure or an ending out of the reading: a word of a payment in one would leave the wrong one. */
        private val SETS_ASIDE = listOf(
            WordList.AVAILABLE_WORDS, WordList.BALANCE_WORDS, WordList.BALANCE_KINDS, WordList.LIMIT_WORDS, WordList.OUTSTANDING_WORDS,
            WordList.OTHER_PARTY_WORDS,
        )

        /** For each list, the words that no entry added to it may hold. */
        private val BARRED: Map<WordList, Regex> = buildMap {
            fun bar(list: WordList, words: Collection<String>) = put(list, Regex("""\b${oneOf(words.toSet())}\b"""))
            for (list in TELLS) {
                val group = DIRECTIONS.firstOrNull { list in it }
                val opposite = if (group != null) group - list + WordList.TRANSFER_RAILS else if (list in NAMES) DIRECTIONS[0] - WordList.MONEY_OUT else emptyList()
                bar(list, (opposite + DENIES + OTHER_FIGURES).flatMap { it.core } + if (group != null) NO_WAY else emptyList())
            }
            bar(WordList.TRANSFER_RAILS, (DIRECTIONS.flatten() + DENIES).flatMap { it.core })
            // The wallet reader knows money back by the same nouns.
            bar(WordList.BACK_NOUNS, (DIRECTIONS.flatten() - WordList.BACK_NOUNS + WordList.TRANSFER_RAILS + DENIES + OTHER_FIGURES).flatMap { it.core } + NO_WAY)
            for (list in SETS_ASIDE) bar(list, DIRECTIONS.flatten().flatMap { it.core } + if (list == WordList.BALANCE_WORDS) COMMON else emptyList())
            // As a condition, a word of the payment itself would hide every credit there is.
            bar(WordList.CONDITIONS, (DIRECTIONS.flatten() + WordList.TRANSFER_RAILS + WordList.TXN_NOUNS).flatMap { it.core } + NO_WAY + listOf("amount", "rs", "inr"))
            // They only label an account, and no ordinary one.
            for (list in listOf(WordList.PPF_ACCOUNTS, WordList.SSY_ACCOUNTS, WordList.RD_ACCOUNTS, WordList.FD_ACCOUNTS)) {
                bar(list, listOf("saving", "savings", "current", "salary"))
            }
            // Taken out of a name, such a word would no longer say that the payment beside it was not made: "at Acme Store DECLINED".
            for (list in listOf(WordList.NAMING_WORDS, WordList.OUTCOME_WORDS)) {
                val kept = if (list == WordList.OUTCOME_WORDS) listOf(WordList.OTP_NAMES, WordList.CODES_AND_REQUESTS) else DENIES + DIRECTIONS.flatten()
                bar(list, kept.flatMap { it.core }.flatMap { it.split(' ') })
            }
        }

        /**
         * True for a word of [list] that the app has not and that holds a word it knows to say otherwise: "debited" for money in,
         * "is due" for money out. The reader leaves it out and does not refuse the pack: which words those are is known here
         * alone, and `ParseRulesTest` proves that the shipped file has none.
         */
        internal fun isBarred(list: WordList, words: String): Boolean =
            words !in list.core && (BARRED[list]?.containsMatchIn(words) == true || (list == WordList.CONDITIONS && isCommon(words)))

        internal fun oneOf(words: Collection<String>): String =
            words.sortedWith(compareBy({ -it.length }, { it })).joinToString("|", "(?:", ")") { it.replace("'", "['\u2019]") }

        /** Throws [IllegalArgumentException] for a part that breaks any rule of data-pack.md section 17. */
        fun parse(bytes: ByteArray): ParseRules {
            val file = StrictJson.decode(File.serializer(), bytes)
            require(file.format == 1) { "parse rules: unknown format" }
            require(file.lists.keys == WordList.entries.mapTo(HashSet()) { it.id }) { "parse rules: a list is missing or unknown" }
            val lists = WordList.entries.associateWith { file.lists.getValue(it.id) }
            for ((list, words) in lists) {
                require(words.size in 1..MAX_WORDS) { "parse rules: ${list.id} is empty or too long" }
                require(words.toSet().size == words.size) { "parse rules: ${list.id} has an entry twice" }
                require(words.all { fits(list.kind, it) }) { "parse rules: ${list.id} has a bad entry" }
            }
            for (group in DIRECTIONS) for (list in group) for (other in group + NOT_MADE) {
                require(list == other || lists.getValue(list).none { it in lists.getValue(other) }) { "parse rules: ${list.id} and ${other.id} have an entry in common" }
            }
            return ParseRules(lists)
        }

        private fun fits(kind: WordList.Kind, words: String): Boolean =
            words.length in 2..MAX_LENGTH && WORDS.matches(words) && words.any { it in 'a'..'z' } && when (kind) {
                WordList.Kind.GRAMMAR -> true
                WordList.Kind.SINGLE -> ' ' !in words
                WordList.Kind.PHRASES -> !isCommon(words)
                WordList.Kind.ANYWHERE -> words.length >= MIN_ANYWHERE && !isCommon(words)
            }

        private fun isCommon(words: String): Boolean = words.split(' ').all { it in COMMON }
    }
}

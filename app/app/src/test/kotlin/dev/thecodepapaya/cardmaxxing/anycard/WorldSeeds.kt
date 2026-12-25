package dev.thecodepapaya.cardmaxxing.anycard

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Names the seeds a failed test's worlds were made from, in the failure itself, so a report alone says what to run again. */
class WorldSeeds : TestRule {
    private val used = LinkedHashSet<Int>()

    /** Notes [seed] and gives it back. */
    fun use(seed: Int): Int = seed.also { used += it }

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            used.clear()
            try {
                base.evaluate()
            } catch (e: AssumptionViolatedException) {
                throw e
            } catch (e: Throwable) {
                throw AssertionError("[WorldGenerator seeds $used] ${e.message ?: e}", e)
            }
        }
    }
}

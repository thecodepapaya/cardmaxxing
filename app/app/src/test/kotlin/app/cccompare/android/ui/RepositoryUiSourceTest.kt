package app.cccompare.android.ui

import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.RepositoryUiSource
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BenefitUsageLogged
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.BillingCycleMethod
import app.cccompare.core.model.EventSource
import org.junit.Assert.assertEquals
import org.junit.Test

class RepositoryUiSourceTest {
    @Test fun statementDaysPreferOverrideAndSkipMethodNone() {
        val cycles = FakeData.cycles + BillingCycleEstimate(FakeData.COMPASS, null, BillingCycleMethod.NONE, 0.0, 0, 0, null, null, null)
        val instruments = FakeData.instruments.map { if (it.id == FakeData.HARBOR) it.copy(statementDayOverride = 28) else it }
        assertEquals(mapOf(FakeData.AURORA to 5, FakeData.HARBOR to 28), RepositoryUiSource.statementDays(instruments, cycles))
    }

    @Test fun manualUseIsAManualBenefitUsageEvent() {
        val e = RepositoryUiSource.manualUse(FakeData.AURORA, BenefitType.RAILWAY_LOUNGE, FakeData.NOW, "u-1")
        assertEquals("manual:u-1", e.id.value)
        val ev = e.event as BenefitUsageLogged
        assertEquals(e.id, ev.id)
        assertEquals(EventSource.Manual, ev.source)
        assertEquals(1, ev.count)
        assertEquals(FakeData.NOW, ev.occurredAt)
        assertEquals(BenefitType.RAILWAY_LOUNGE, ev.benefitType)
    }
}
